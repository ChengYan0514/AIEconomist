# Paperflow v2（AI Economist）全栈性能优化与架构精简实施方案

> 文档状态：方案定稿（待实施）。基于真实生产数据库 `EXPLAIN (ANALYZE, BUFFERS)`、线上 vLLM / Milvus / MinerU 4.1.3 实测剖析与全栈源码审计制定。
>
> 适用项目：AI Economist / Paperflow v2

[术语表](../GLOSSARY.md) · [数据库现状](database.md) · [OpenAPI 契约](openapi.yaml) · [向量化方案](vectorization-design.md) · [ADR 0002](adr/0002-causal-fact-write-boundary.md) · [ADR 0003](adr/0003-causal-engine-http-sidecar.md) · [ADR 0004](adr/0004-consolidate-paper-and-openalex-tables.md)

---

## 一、目标、锁定约束与第一性原理边界

### 1.1 锁定约束
1. **不增加硬件资源**：沿用现有宿主机（64 在线核 Xeon Platinum 8358 / 500 GiB RAM）、单张 A800 80GB 运行 MinerU、既有 PostgreSQL 18.3 与 Milvus。
2. **PostgreSQL 无 DBA 权限**：不安装 `pg_trgm` 等需要超级用户权限的扩展，不执行 `ALTER ROLE`；参数优化采用普通账号允许的会话级设置（已实测 `widi_chengyan` 可执行 `SET work_mem / random_page_cost / jit`），全文检索采用 PostgreSQL 内核内置 `tsvector` + GIN 索引。
3. **保持向量化模型与集合不变**：保留 `qwen3-embed-8b` 与 `sit_chunks_v3`（468.8 万存量切片），仅实施零精度损失、完全兼容的工程流水线加速。
4. **允许修订 ADR 0003**：保留 `causal-engine` 薄壳无库 HTTP Sidecar 边界与提示词核心语义等价，将执行壳由每篇冷启子进程重构为进程内 `asyncio`，并修复直接浪费 LLM 调用的 Bug。
5. **解析即流式发布（直通流水线）**：将 PDF 解析与全文块入库合并为单一原子的 `PARSE` 流水线；**彻底移除独立的“仅解析 / 重发布”（`JobKind.PUBLISH`、`PaperStatus.READY`、`v2_paper.latest_parse_id`）及所有防御式编程和历史兼容入口**。
6. **遵守仓库工程规范**（见 [AGENTS.md](../AGENTS.md)）：契约先行（Flyway / OpenAPI / ADR / GLOSSARY → 实现 → 测试）、`adapters → 用例 → model`、Java 类 ≤ 200 行 / 方法 ≤ 40 行、一功能一提交。

### 1.2 收益边界与物理 Roofline（实测结论）

| 工作负载 | 当前实测基线 | 方案目标 | 真实倍率 | 约束性质 |
| --- | --- | --- | ---: | --- |
| **管理端/客户端 OLTP 读接口**（论文/期刊/向量概况/因果筛选/搜索/任务） | 126ms – 1,522ms | **0.2ms – 5ms** | **50× – 5,000×** | 纯软件/SQL 熵增，可彻底消除 |
| **非 GPU 批处理**（ZIP 导入/OpenAlex 导入与匹配/任务出队与提交/因果物化） | 串行 / $O(N^2)$ / 19.5s 每页 | 批量流式 / $O(1)$ 出队 / 增量更新 | **50× – 500×** | 纯软件/算法瓶颈，可彻底消除 |
| **因果抽取（`causal-engine`）** | 2 并发冷启子进程 + 无效 LLM 调用 | 同机 `asyncio` 16+ 并发 + 内存 STW + 去 Bug | **15× – 40×**（单篇成本降 2×–4×） | I/O 并发与代码浪费 |
| **MinerU PDF 解析 + 入库（单卡 A800，L1+L2）** | 2.29 pg/s（首篇 103.3s，热态 15.7s/36页） | **35 – 60 pg/s**（首篇 ~7–9s，重复 PDF ~2ms） | **16× – 27×**（重复 **~7,800×**） | 撞单张 A800 全模型 `standard` 物理上限 |
| **全文向量化与对账（单卡 A800，不动模型/集合）** | 存在 1s 休眠 / 515ms 读块 / 13MB REST JSON 气泡 | 贴近单卡实测物理上限 **54 chunks/s**；同步去溢出 | 向量化 **3× – 6×** / 同步 **5× – 15×** | 撞单卡 BF16 8B 模型 FLOPs 上限 |
| **前端交互与首屏** | 单包 606KB JS + 每次写请求串行 `/csrf` + 首页 7 连发 | 路由拆包 ≥50% 瘦身 + 零冗余 RTT + 60fps | 网络减 **50%–90%** / 交互 **10×+** | 工程与渲染优化 |

---

## 二、实测基线证据（2026-12-16 线上采集）

### 2.1 运行时与基础设施实测缺陷
- **JVM 编译器降级**：线上由 `mvn spring-boot:run` 启动的后端进程实际携带 **`-XX:TieredStopAtLevel=1`**，C2 服务端 JIT 完全关闭，CPU 密集路径损失 3×–5× 性能。
- **PostgreSQL 18.3（远端 `192.168.168.30`，RTT 0.254ms）**：服务器 `shared_buffers = 320 GB`、`effective_cache_size = 800 GB`、`max_connections = 300`，但客户端默认 `work_mem = 8 MB`（大表排序频繁落盘）、`random_page_cost = 4`（诱导全表扫）、`jit = on`（导致 23ms 查询花 148ms 做 LLVM 编译）；应用侧 HikariCP `maximum-pool-size` 仅 **8**。
- **核心表规模与异常统计**：
  - `block`：33,680,608 行（18 GB），`seq_scan = 10,645`；
  - `paper_claim_table`：804,746 行（565 MB），`seq_scan = 511`；
  - `v2_causal_edge_index`：478,429 行（322 MB），`v2_causal_edge_effect_lower` 索引 `idx_scan = 0`；
  - `claim_table`：478,414 行（131 MB），存在完全重复唯一索引 `claim_table_claim_hash_key`（35MB）与 `uq_causal_claim_hash`（27MB）；
  - `v2_paper`：182,982 行（206 MB），V11 专建覆盖索引 `v2_paper_journal_agg`（36MB）`idx_scan = 0`；仅涉及 **54 本期刊**；
  - `v2_causal_run`：10 行，**`seq_scan = 985,484`**；`v2_job_item`：28 行，**`seq_scan = 172,048`**；
  - `dataset_20241125`（OpenAlex 只读快照）：`works` 2.61 亿行（304 GB）、`works_locations` 2.88 亿行（43 GB，无 `(source_id, work_id)` 复合索引）、`works_primary_locations` 2.10 亿行（47 GB，已有 `(source_id, work_id)` 复合索引）、`sources` 25.8 万行（90 MB）。

### 2.2 热查询实测 `EXPLAIN (ANALYZE, BUFFERS)`
| 查询 | 实测耗时 | 关键执行计划证据 |
| --- | ---: | --- |
| 论文列表首页（`PaperMapper.listWithClaims` + `count`） | **323.0 ms**（237.8 + 85.2） | 无 `(updated_at DESC, paper_id)` 索引，全表 18.3 万行外部排序**落盘 29.2 MB**；`vectorFilterJoin` 在 `LIMIT` 前计算全表 `md5` + `EXISTS` |
| 因果状态筛选（`causalStatus=NOT_EXTRACTED`） | **1,404.9 ms** | 循环扫描 `v2_causal_run` **178,253 次**，命中 **783,360 buffers（6.1 GB）** |
| 向量概况统计（`VectorMapper.counts`） | **1,521.8 ms** | 18.3 万行 × 2 次 `md5()` + 3 次 `v2_job_item` 扫表，无缓存 |
| 期刊目录汇总（`JournalMapper.listAllWithClaims`） | **465.6 ms** | 仅 54 本期刊，每 15s 重扫 80.5 万行 `paper_claim_table` + 18.3 万行 `v2_paper`（**2.78 GB 缓冲**） |
| 论文关键词搜索（`q='monetary'` count） | **149.1 ms** | `strpos(lower(...))` 阻断索引，4 核并行全表扫 |
| OpenAlex 期刊自动补全（`OpenAlexMapper.sources`） | **126.1 ms** | `strpos(lower(display_name))` 全表扫 25.8 万行 |
| OpenAlex 导入 1 页 500 篇（`snapshotWorks`） | **19,469.3 ms** | 每 500 篇重扫+排序 43GB `works_locations` + 随机读 304GB `works` |
| 向量化读 64 篇旧库块（`VectorMapper.legacyBlocks`） | **515.5 ms**（冷 1,200ms） | `LEFT JOIN` 触发全表扫 53 万行 `block_table` + 37.8 万行 `block_image`（43,846 buffers）；条件标量子查询实测降至 **2,637 buffers / 纯执行 23.3ms**（其余 148ms 为 PG JIT 误触发） |
| 旧库全文第 1 页（`FullTextMapper.legacyBlocks`） | **184.4 ms** | 对 85%+ 纯文本块仍 5 表 `LEFT JOIN` + 逐行常量 `text_file` 子查询 |

### 2.3 AI 服务实测剖析（vLLM 与 MinerU 4.1.3）
- **vLLM `qwen3-embed-8b`（唯一 ~2,886 字符块，单卡 A800）**：
  - `encoding_format: "float"` 单并发：**39.5 chunks/s**，响应 **2.67 MB/批**（Python JSON 浮点序列化占 36% 耗时）；
  - `encoding_format: "base64"` 单并发：**53.6 chunks/s（+36%）**，响应 **0.67 MB/批（4× 瘦身）**，单流即打满单卡物理天花板（4 并发 `float` 为 54.1 chunks/s）。
- **MinerU 4.1.3（`nsfc-mineru-production:4.1.3-v2`，实测 36 页真实论文 `single-test-paper.pdf`）**：
  - 冷启动首篇 **103.28s**（vLLM 编译加载 66.7s + 首次 Triton JIT ~15s）；热态 `standard` **15.70s**（2.29 pg/s），显存总占用仅 **9.3 GB / 80 GB**（小模型 1.1 GB + vLLM 8.2 GB，KV Cache 峰值仅 **2.1%**）；
  - **单篇 15.69s 耗时真相**：
    1. `OCR-det` 图片缩放 `DetResizeForTest` 独占 **5.41s（34.5%）**：容器内 `docvortex.foundation._image_numeric.resize_image` 用 `tolist()` + `tobytes()` 替代 OpenCV，实测 421 个块耗时 **5.409s**，而容器内已安装的 `cv2.resize` 仅需 **0.065s（快 83 倍）**；
    2. `OCR-det` 其余预处理/推理/后处理 **~2.37s（15.1%）**，文本回填/裁图/打包 **~4.3s（27.4%）**；
    3. `VLM Predict`（1.2B）仅 **2.00s（12.7%）**，`Layout`（batch=2）**1.18s**，`Render+MFR` **0.55s**；
  - **并发陷阱**：`mineru/model/runtime/execution.py` 的 `local_model_stage` 对全部非 VLM 阶段（占 82% 耗时）加了进程内全局 `threading.RLock`，单进程调大 `--concurrency` 受阿姆达尔定律限制最多只快 **~1.22×**；同时 `nsfc_production_engine.py` 硬编码锁死了嵌入式 vLLM 的 `gpu_memory_utilization=0.1`、`max_num_batched_tokens=2048`、`enable_prefix_caching=False`。必须拆为**独立 `vlm-server` + 多进程 `api-server` + `mineru-router`** 才能吃满单张 A800 与 64 核 CPU。

---

## 三、分阶段实施方案（6 阶段 / 15 原子提交）

```mermaid
flowchart TD
    S0["Stage 0: 契约与 ADR 先行（Commit 1）<br/>ADR 0007 + 修订 ADR 0002/0003 + GLOSSARY + OpenAPI"]
    S1["Stage 1: 运行时与 DB 底座（Commit 2）<br/>全量 C2 JIT + Gzip + HikariCP 24 + PG 会话参数 + 认证/资产缓存"]
    S2["Stage 2: 解析即流式发布 + 单卡 MinerU L1/L2（Commit 3–5）<br/>V15 + 共享 vlm-server/多进程 router/cv2 补丁 + 异步 PARSE 池"]
    S3["Stage 3: 读模型物化与非 GPU 批处理（Commit 6–9）<br/>V16 物化状态/期刊/因果投影 + tsvector + O(1) 队列 + OpenAlex/ZIP/Match"]
    S4["Stage 4: 向量化无损消泡与同步提速（Commit 10–11）<br/>base64 嵌入 + legacyBlocks 改写 + Milvus gRPC insert + 去休眠双缓冲 + Sync"]
    S5["Stage 5: Causal Engine asyncio 与增量图谱（Commit 12–13）<br/>进程内 asyncio + 内存 STW + 修 3 大 Bug + 增量边更新 + 4N→4 SQL"]
    S6["Stage 6: 客户端去锁与前端 60fps 精简（Commit 14–15）<br/>去读锁 FOR UPDATE + Enricher 拆分 + 非阻塞轮询 + CSRF/拆包/画布/虚拟化"]

    S0 --> S1 --> S2 --> S3
    S1 --> S4
    S3 --> S5
    S3 --> S6
```

---

### Stage 0：契约、术语与 ADR 先行（Commit 1）

1. **新增 [ADR 0007](adr/0007-streaming-parse-and-publish.md)**（待创建）：
   - 明确 PDF 解析与全文发布合为单一原子的 `PARSE` 直通流水线；移除 `JobKind.PUBLISH`、`PaperStatus.READY`、`v2_paper.latest_parse_id` 及所有独立发布入口与兼容层；对原件记录 SHA-256 哈希，同哈希+同档位直接复用解析产物。
2. **局部修订 [ADR 0003](adr/0003-causal-engine-http-sidecar.md)**：
   - 保持无库 HTTP Sidecar 架构与提示词核心语义等价，放开对执行壳与 Bug 的“原样保留”约束，升级为进程内 `asyncio` 并修复 `"null_effect"`、空串、45× 重试与 STW 内存矩阵。
3. **局部修订 [ADR 0002](adr/0002-causal-fact-write-boundary.md)**：
   - 主库增设 `v2_causal_paper_stats` 论文级因果统计投影表；`v2_causal_edge_index` 改为发布时按受影响 `claim_id` 增量更新，快照表 `v2_causal_snapshot` 采用 10s trailing-edge 防抖刷新。
4. **同步更新 [GLOSSARY.md](../GLOSSARY.md) 与 [docs/openapi.yaml](openapi.yaml)**：
   - `PaperStatus` 精简为 `[UNPROCESSED, PUBLISHED, FAILED, UNSUPPORTED]`；
   - `JobKind` 精简为 `[ORIGINAL_IMPORT, PARSE, MATCH, METADATA, VECTORIZE, VECTOR_SYNC]`（保留 `ORIGINAL_IMPORT` 预检的 `JobState.READY` / `JobItemState.READY`）；
   - `Paper` / `JournalSummary` / `JournalYearStats` 移除 `latestParseId`、`readyCount`、`ready`；
   - 新增聚合概况接口 `GET /api/overview/summary`；
   - `PDF_PARSE` 覆盖解析即发布，`FULL_TEXT_IMPORT` 继续用于向量化/同步/移除。

---

### Stage 1：运行时与数据库底座调优（Commit 2）

| 涉及文件 | 改造要点 |
| --- | --- |
| [backend/src/main/resources/application.yml](../backend/src/main/resources/application.yml) | HikariCP `maximum-pool-size: 24`、`minimum-idle: 8`；配置 `connection-init-sql: "SET work_mem = '64MB'; SET random_page_cost = 1.1; SET jit = off;"`；开启 `server.compression.enabled: true`（`min-response-size: 1024`） |
| [backend/pom.xml](../backend/pom.xml) / [README.md](../README.md) | 生产与压测运行禁用 `-XX:TieredStopAtLevel=1`，确保启用完整 C2 JIT 与合理 G1GC 堆配置（`-Xms2g -Xmx8g`） |
| [WorkspaceAccess.java](../backend/src/main/java/com/paperflow/adapters/web/WorkspaceAccess.java) | 为 `accounts.access(username)` 增加 `ConcurrentHashMap` 短缓存（30s TTL），并在用户/角色/密码变更时立即失效，消灭全请求认证查库 |
| [FullTextController.java](../backend/src/main/java/com/paperflow/adapters/web/FullTextController.java) / [JobController.java](../backend/src/main/java/com/paperflow/adapters/web/JobController.java) | `/file` 与 `/asset` 增加 `ETag` 与 `Cache-Control: private, max-age=3600`；`ContentBlock.attributes` 与 `JobSummary.scope` 改用 `@JsonRawValue String` 消除多余 JSON 解析再序列化 |

---

### Stage 2：解析即流式发布 + 单卡 MinerU L1/L2 与异步调用架构（Commit 3–5）

#### 2.1 数据库迁移 `V15__streaming_parse_and_core_indexes.sql`（Commit 3）
```sql
-- 1. 清理历史 READY 状态（生产仅 5 行）并删除废弃的 latest_parse_id；补充原件内容哈希与解析档位列
UPDATE v2_paper SET legacy_status = 'UNPROCESSED' WHERE legacy_status = 'READY';
ALTER TABLE v2_paper DROP COLUMN IF EXISTS latest_parse_id;
ALTER TABLE v2_paper ADD COLUMN IF NOT EXISTS original_sha256 char(64);
ALTER TABLE v2_parse_artifact ADD COLUMN IF NOT EXISTS original_sha256 char(64);
ALTER TABLE v2_parse_artifact ADD COLUMN IF NOT EXISTS parse_tier varchar(32);

-- 2. 清理历史开发期 PUBLISH 任务并收紧 v2_job_kind_check（无兼容分支）
DELETE FROM v2_job_item WHERE kind = 'PUBLISH';
DELETE FROM v2_job WHERE kind = 'PUBLISH';
ALTER TABLE v2_job DROP CONSTRAINT IF EXISTS v2_job_kind_check;
ALTER TABLE v2_job ADD CONSTRAINT v2_job_kind_check
    CHECK (kind IN ('ORIGINAL_IMPORT', 'PARSE', 'MATCH', 'METADATA', 'VECTORIZE', 'VECTOR_SYNC'));

-- 3. 高收益核心索引
CREATE INDEX v2_paper_active_recent ON v2_paper (updated_at DESC NULLS LAST, paper_id) WHERE archived_at IS NULL;
CREATE INDEX v2_paper_source_recent ON v2_paper (source_id, updated_at DESC NULLS LAST, paper_id) WHERE archived_at IS NULL;
CREATE INDEX v2_parse_artifact_hash ON v2_parse_artifact (original_sha256, parse_tier) WHERE original_sha256 IS NOT NULL;
CREATE INDEX v2_parse_artifact_paper ON v2_parse_artifact (paper_id);
CREATE INDEX v2_audit_event_obj ON v2_audit_event (object_type, object_id, occurred_at DESC);
CREATE INDEX v2_audit_event_actor ON v2_audit_event (actor, occurred_at DESC);
CREATE INDEX v2_audit_event_action ON v2_audit_event (action, occurred_at DESC);

-- 4. 移除 claim_table 重复唯一索引
DROP INDEX IF EXISTS uq_causal_claim_hash;
```

#### 2.2 单张 A800 的 MinerU L1 + L2 容器拓扑（Commit 4）
无需重做基础镜像，新增只读挂载脚本并更新 [compose.yaml](../compose.yaml) 与 [scripts/services/mineru.sh](../scripts/services/mineru.sh)：
1. **`scripts/mineru/sitecustomize.py`**（挂载至 `/usr/local/lib/python3.12/site-packages/sitecustomize.py`）：
   - 将 `docvortex.foundation._image_numeric.resize_image` 替换为容器内已安装的 `cv2.resize`（5.409s → 0.065s，保持插值模式与输出 shape/dtype 一致）；
   - 将 `LAYOUT_BASE_BATCH_SIZE` 调至 `8`（有效 batch=16）、`OCR_DET_BASE_BATCH_SIZE` 调至 `16`；
   - 覆盖 `mineru.parser.task_outputs.build_task_output`：使用 `ZIP_STORED`（零压缩）、去掉 `structured_content.json` 的 `indent=2`、跳过 Paperflow 不消费的 `middle_json.json`。
2. **`scripts/mineru/entrypoint.sh`**（单容器单卡编排）：
   - 启动 **1 个共享 `mineru-kit vlm-server`**（`127.0.0.1:30000`，`--gpu-memory-utilization 0.25 --max-num-batched-tokens 16384 --enable-prefix-caching --max-num-seqs 128`，绕开 `nsfc_production_engine.py` 的 `0.1` 与 `2048` 锁）；
   - 启动 **12 个独立 `mineru-kit api-server`**（`127.0.0.1:30101..30112`，`--vlm-server-url http://127.0.0.1:30000 --preload-models --concurrency 2`，`MINERU_PDF_RENDER_THREADS=6`，`OMP_NUM_THREADS=2`，可由 `PAPERFLOW_MINERU_WORKERS` 调节；总显存 ~33–36 GB 完美运行于单张 A800，彻底绕过 `local_model_stage` 全局锁与 GIL）；
   - 启动镜像自带 **`mineru-router`**（监听 `0.0.0.0:8000` → 宿主机 `127.0.0.1:18002`）统一路由全部 Worker；
   - 挂载 `./var/mineru-cache:/root/.cache/vllm` 持久化 `torch.compile` 缓存，消除重启重编译。

#### 2.3 Paperflow 直通式异步 `PARSE` 引擎与旧入口清理（Commit 5）
- **删除旧入口（无兼容壳）**：
  - 后端：移除 `JobKind.PUBLISH`、`PaperStatus.READY`、`FullTextService.publish()`、`FullTextMapper.markParsed()` / `legacyContent()`、`Paper.latestParseId()`、`PaperView.latestParseId`、`JournalSummary.readyCount`、`JournalYearStats.ready`；
  - 前端：清理 [papers/detail.tsx](../frontend/src/papers/detail.tsx)、[papers/library.tsx](../frontend/src/papers/library.tsx)、[papers/forms.tsx](../frontend/src/papers/forms.tsx)、[jobs.tsx](../frontend/src/jobs.tsx)、[journals.tsx](../frontend/src/journals.tsx)、[overview.tsx](../frontend/src/overview.tsx)、[types.ts](../frontend/src/types.ts)、[permissions.ts](../frontend/src/permissions.ts) 中的 `PUBLISH` / `READY` / `latestParseId` 按钮、选项与文案。
- **新建 `ParsePipelineWorker`**（从 `JobWorker` 彻底独立）：
  - 维护 **24 个并发在途解析槽位**，批量领取 `kind='PARSE'` 任务项；
  - **SHA-256 去重复用**：原件上传/导入时同步写入 `v2_paper.original_sha256`；解析前若命中同 `(original_sha256, tier)` 已有产物，直接复用块并完成发布（0 GPU）；
  - **批提交 + 统一轮询 + 单篇完成即流式入库**：
    - 重写 [MineruTasks.java](../backend/src/main/java/com/paperflow/adapters/files/MineruTasks.java)：支持 8–16 篇组成一个 `/v1/tasks` 批任务、单请求 HTTP 超时固定 **20s**、单一 300ms 轮询循环，任一文件 `completed` 立即异步流式下载；
    - 合并 [MineruBundle.java](../backend/src/main/java/com/paperflow/adapters/files/MineruBundle.java) 与 [MineruContent.java](../backend/src/main/java/com/paperflow/adapters/files/MineruContent.java)：解压流中图片与 `markdown.md` 直接落盘，`structured_content.json` 边落盘边用 Jackson `JsonParser` **流式解析**为 `ContentBlock` 批次（直接丢弃 `'discarded'` 块，峰值堆 < 5MB）；
    - 单事务原子提交：单表 `SELECT ... FROM v2_paper WHERE paper_id = ? FOR UPDATE` → `addArtifact` → 批量 `addBlocks` → `markPublished`（置 `published_parse_id` 与物化状态 `PUBLISHED`）→ 完成任务项与审计。

---

### Stage 3：读模型物化、内置全文检索与非 GPU 批处理重构（Commit 6–9）

#### 3.1 数据库迁移 `V16__materialized_projections_and_search.sql`（Commit 6）
1. **`v2_paper` 物化列与内置全文索引**（零扩展权限依赖）：
   - 新增 `paper_status varchar(20) NOT NULL`（`UNPROCESSED` / `PUBLISHED` / `FAILED` / `UNSUPPORTED`），一次性回填后由写路径维护，**删除并替代 `v2_paper_read` 视图**；
   - 新增生成列 `snapshot_hash text GENERATED ALWAYS AS (md5(file_revision::text || '|' || COALESCE(published_parse_id::text, '') || '|' || COALESCE(source_id, '') || '|' || COALESCE(publication_year::text, '0') || '|' || COALESCE(btrim(doi), ''))) STORED`；
   - 新增生成列 `search_tsv tsvector GENERATED ALWAYS AS (to_tsvector('simple', COALESCE(title, '') || ' ' || COALESCE(authors, '') || ' ' || COALESCE(doi, '') || ' ' || paper_id)) STORED` + `CREATE INDEX v2_paper_search_gin ON v2_paper USING GIN (search_tsv)`；
   - 新增 `latest_causal_status varchar(24)` 与部分索引 `(paper_status, updated_at DESC NULLS LAST, paper_id) WHERE archived_at IS NULL`。
2. **新增主库投影表 `v2_causal_paper_stats` 与 `v2_journal_stats`**：
   - `v2_causal_paper_stats (work_id varchar(64) PRIMARY KEY, claim_count int NOT NULL, standard_claim_count int NOT NULL, variable_count int NOT NULL)`，一次性从 `paper_claim_table` 回填，发布时增量维护；
   - `v2_journal_stats (source_id varchar(128) PRIMARY KEY, display_name text, ...)`，仅 54 行，写入后按 `source_id` 单行异步刷新（<2ms）并推送至无锁内存快照。
3. **`v2_job` / `v2_job_item` 队列与列表提速**：
   - `v2_job_item` 新增 `job_created_at timestamptz NOT NULL` + 部分索引 `(kind, job_created_at, sequence, job_id) WHERE state = 'QUEUED'`（$O(1)$ 出队）与 `(job_id, state, sequence)`；
   - `v2_job` 新增计数汇总列与 `state` / `finished_at`（消除 `JobMapper.list`/`count` 全历史扫描）；
   - `v2_client_citation_task` 新增 `statement_count int NOT NULL DEFAULT 0`、`selected_count int NOT NULL DEFAULT 0`（消除列表 TOAST JSONB 解压）。
4. **`v2_causal_edge_index` 内置全文索引**：
   - 新增生成列 `search_tsv tsvector GENERATED ALWAYS AS (to_tsvector('simple', COALESCE(cause_standard, '') || ' ' || COALESCE(effect_standard, ''))) STORED` + GIN 索引，替代无索引的 `LIKE '%...%'`。

#### 3.2 核心读 SQL 与导出重构（Commit 7）
- [PaperMapper.xml](../backend/src/main/resources/mapper/PaperMapper.xml)：直查 `v2_paper`（`archived_at IS NULL` 命中部分索引）；常规列表把 `v2_paper_vector` 移出 `page_rows` 仅关联 20 行并直比 `snapshot_hash`；关键词查询改走 `search_tsv` GIN + ID/DOI 等值索引；`selectExportWithClaims` 只查 7 列无 JOIN，[PaperCsvController.java](../backend/src/main/java/com/paperflow/adapters/web/PaperCsvController.java) 改 Keyset 分页流式输出（每 2,000 行释放连接）。
- 新增 `GET /api/overview/summary` 合并论文/向量/因果计数为 1 次 <1ms 查询。
- [FullTextMapper.xml](../backend/src/main/resources/mapper/FullTextMapper.xml)：`legacyBlocks` 按 `b.block_type` 条件化标量子查询并外提常量 `text_file` 路径。
- [OpenAlexMapper.xml](../backend/src/main/resources/mapper/OpenAlexMapper.xml)：`sources` 精确 ID 改为 `id = upper(#{q})` 命中主键，并缓存在线期刊目录。
- 删除 [RemoteCausalPaperStore.java](../backend/src/main/java/com/paperflow/adapters/persistence/RemoteCausalPaperStore.java) 与 [RemoteCausalJournalStore.java](../backend/src/main/java/com/paperflow/adapters/persistence/RemoteCausalJournalStore.java) 中每请求扫全库的 `CausalClaimSnapshot` `unnest` 传输，统一读 `v2_causal_paper_stats`。

#### 3.3 队列拆分、批量导入与 OpenAlex 重构（Commit 8–9）
- **独立执行器拆分**（[WorkspaceConfiguration.java](../backend/src/main/java/com/paperflow/main/WorkspaceConfiguration.java)、[JobWorker.java](../backend/src/main/java/com/paperflow/job/JobWorker.java)）：拆为 `ParsePipelineWorker`、`MetadataWorker`、`FastJobWorker`（`ORIGINAL_IMPORT`/`MATCH`），事件唤醒 + 连续排空（删 40 条 1s 休眠）+ `claim` `RETURNING` 带出 `username`。
- **[JobService.java](../backend/src/main/java/com/paperflow/job/JobService.java)**：轻量 `getManyForJob()` 零 JOIN + `unnest` 批量审计插入；[JobController.java](../backend/src/main/java/com/paperflow/adapters/web/JobController.java) 复用 `JobSummary` 计数消除重复 `countItems`。
- **[OriginalImports.java](../backend/src/main/java/com/paperflow/original/OriginalImports.java) & [ZipOriginalArchive.java](../backend/src/main/java/com/paperflow/adapters/files/ZipOriginalArchive.java)**：预检按去重 `sourceId` 1 次校验、按 `(sourceId, year)` 1 次加载身份集合；复用单 `ZipFile` 句柄批量解压、CSV 流式解析、终态清理 `imports/{uuid}/batch.zip`。
- **[OpenAlexService.java](../backend/src/main/java/com/paperflow/openalex/OpenAlexService.java)**：
  - `importWorks`：单次流式或利用 `works_primary_locations(source_id, work_id)` 复合索引获取全部 `work_id`，按 1,000 ID 批量拉取 `works`/`authors`/`topics` 并以 `unnest` 数组参数写入（19.5s/页 → <200ms/页）；
  - `match`：按 `(sourceId, year)` 批量执行，先匹配规范化标题，仅对标题命中的 1–2 条 `work_id` 查询 `work_author`。

---

### Stage 4：向量化与同步无损消泡（Commit 10–11）

保持 `qwen3-embed-8b` 与 `sit_chunks_v3` 完全兼容不变：
- **Commit 10（嵌入、读块与流水线去泡）**：
  - [EmbeddingRestClient.java](../backend/src/main/java/com/paperflow/adapters/vector/EmbeddingRestClient.java)：切换 `"encoding_format": "base64"` + `ByteBuffer.order(LITTLE_ENDIAN).asFloatBuffer()` 解码；
  - [scripts/services/qwen3-embed.sh](../scripts/services/qwen3-embed.sh)：`--max-model-len 4096 --no-enable-prefix-caching --max-num-batched-tokens 32768 --max-num-seqs 256`；
  - [VectorMapper.xml](../backend/src/main/resources/mapper/VectorMapper.xml)：`legacyBlocks` 改为已实测验证的 `CASE WHEN block_type` 标量子查询（43,846 → 2,637 buffers，515ms → ~23ms）；`publishedBlocks` 改传 `uuid[]` + `ORDER BY b.parse_id, b.sequence`；`counts` 直用 `v2_paper.snapshot_hash` 生成列；
  - [VectorPipeline.java](../backend/src/main/java/com/paperflow/vector/VectorPipeline.java)：将跳过判断移至 `loadBlocks()` 之前；
  - [VectorJobWorker.java](../backend/src/main/java/com/paperflow/vector/VectorJobWorker.java) / [VectorBatchWriter.java](../backend/src/main/java/com/paperflow/vector/VectorBatchWriter.java)：去 1s 批间休眠、双缓冲预取下批、`CompletionService` + 有界队列解耦 embed 与写库、调度池 3→6 线程；`VectorCleanup` 批量 `unnest`；`VectorCompatibility` 去除全局 `synchronized` 锁。
- **Commit 11（Milvus gRPC 二进制 `insert` 与 `VECTOR_SYNC` 调批）**：
  - 引入 `io.milvus:milvus-sdk-java` 以 gRPC 二进制 `insert`（配瞬态重试）替代 13MB REST JSON `upsert`，消除百万级浮点 ASCII 编解码、52MB G1GC Humongous 分配与 DeltaLog 无效墓碑；
  - [VectorSyncService.java](../backend/src/main/java/com/paperflow/vector/VectorSyncService.java)：已索引批次 `200 → 80`（满载 16 线程并消除 16,384 行丢弃抖动），未索引前缀按 40 分片并行派发，JSON 流式解析。

---

### Stage 5：Causal Engine `asyncio` 重构与增量图谱（Commit 12–13）

- **Commit 12（Python `causal-engine/` 重构）**：
  - [causal-engine/Dockerfile](../causal-engine/Dockerfile) 移除 `PYTHONDONTWRITEBYTECODE=1`；
  - [causal-engine/app.py](../causal-engine/app.py) 与 `engine/platform_entry.py`：废除 `subprocess.Popen`，改用**进程内 `asyncio` 协程池**（默认并发 `16`）+ 共享 `AsyncOpenAI` / `httpx.AsyncClient` 连接池 + 启动常驻预归一化 `stw_norm` 矩阵（冷启动加 `asyncio.Lock` 与文件锁，不扣论文 `CallBudget`）；阶段数据内存流转，移除每调用写两次 `usage.json` 的磁盘锁争用；`_cleanup_expired()` 改后台定时任务；暴露 `/v1/runs/{id}/events` SSE；
  - 修复 3 大 LLM 浪费 Bug：[stage1_response_schema.json](../causal-engine/engine/schemas/stage1_response_schema.json) 统一 `"null_effect"`；[stage0_34.py](../causal-engine/engine/scripts/stage0_34.py) 过滤空串 + 确定性映射表 + 剩余异常值 4 字段合并 1 次调用；3 层嵌套重试收敛为单层指数退避（4xx / 预算耗尽快速失败）；清理 Prompt LaTeX 壳与 JSON 缩进；`map.py` 并发嵌入 + `entity_norm @ stw_norm.T`。
- **Commit 13（Java 因果编排与读侧增量更新）**：
  - [JdbcCausalFactReader.java](../backend/src/main/java/com/paperflow/adapters/persistence/JdbcCausalFactReader.java) & [CausalReadModelRefresher.java](../backend/src/main/java/com/paperflow/causal/graph/CausalReadModelRefresher.java)：移除每请求 `to_regclass(...)`，缓存 `datasetRevision` 3s，重建期间共享旧对象；全量重建从 7 扫减至 2 扫；单篇发布改为按 `claim_id` **增量更新 `v2_causal_edge_index`** + 更新 `v2_causal_paper_stats` + 10s 防抖刷新快照；
  - [CausalGraphService.java](../backend/src/main/java/com/paperflow/causal/graph/CausalGraphService.java)：`searchPapers` 下推至 SQL（`v2_causal_paper_stats`），图谱变量检索走 `search_tsv` GIN；
  - [JdbcCausalFactWriter.java](../backend/src/main/java/com/paperflow/adapters/persistence/JdbcCausalFactWriter.java)：4N 逐行 SQL 改为批量 CTE `INSERT ... ON CONFLICT DO NOTHING` + `SELECT` + `batchUpdate`；去重复读块哈希；
  - [CausalBatchRunner.java](../backend/src/main/java/com/paperflow/causal/extraction/CausalBatchRunner.java)：改接引擎 SSE（加内存取消标记）替代 400ms DB+HTTP+磁盘轮询，异步派发前端 SSE。

---

### Stage 6：客户端工作台去锁与前端 60fps 精简（Commit 14–15）

- **Commit 14（客户端后端 `com.paperflow.client.*`）**：
  - [CitationTaskService.java](../backend/src/main/java/com/paperflow/client/citation/CitationTaskService.java) / [JdbcCitationTaskStore.java](../backend/src/main/java/com/paperflow/client/adapters/persistence/JdbcCitationTaskStore.java)：`detail()` / `events()` / `export()` 改无锁只读（取消 `FOR UPDATE`）；`events.publish()` 移出 64 分片锁；列表直读 `statement_count` / `selected_count`（去 TOAST JSONB 解压）；默认导出不反序列化 `result_payload`；
  - [JdbcLocalMetadataEnricher.java](../backend/src/main/java/com/paperflow/client/adapters/persistence/JdbcLocalMetadataEnricher.java)：拆分 `OR regexp_replace(doi)` 为索引友好查询，移除 `to_jsonb(a)`；
  - [CitationTaskRunner.java](../backend/src/main/java/com/paperflow/client/citation/CitationTaskRunner.java) / [CitationEngineHttp.java](../backend/src/main/java/com/paperflow/client/adapters/engine/CitationEngineHttp.java)：非阻塞 `ScheduledExecutorService` 状态机 + 增量事件游标 + 15s 单请求超时 + 10s 健康缓存；[JdbcClientJournalStore.java](../backend/src/main/java/com/paperflow/client/adapters/persistence/JdbcClientJournalStore.java) 复用 `v2_journal_stats` 内存快照；预编译格式化正则。
- **Commit 15（前端 `frontend/`）**：
  - [api.ts](../frontend/src/api.ts)：会话内缓存 CSRF（403 自动刷新重试）、`useQuery` / `StwAutocomplete` / `CommandPalette` 接入 `AbortController`、提升 `Intl.DateTimeFormat` 为单例；
  - [overview.tsx](../frontend/src/overview.tsx) 切至 `/api/overview/summary`；[jobs.tsx](../frontend/src/jobs.tsx) / [citations-page.tsx](../frontend/src/client/citations/citations-page.tsx) 隐藏标签暂停轮询；[extraction-detail.tsx](../frontend/src/causal/extraction-detail.tsx) SSE 重载 500ms 节流；[main.tsx](../frontend/src/main.tsx) `/session` 60s 冷却 + 稳定 `Permissions` context + 按路由 `React.lazy` 拆分（`mock-store.ts` 仅 stub 动态导入，模块级缓存 `react-force-graph-2d`）；
  - [CausalForceGraph](../frontend/src/causal/components.tsx) 缓存 `measureText` + `globalScale` LOD 剔除 + `rAF` 节流 `ResizeObserver` + 解耦 `theme`；[ReviewWorkbenchModal](../frontend/src/causal/review-workbench.tsx) `React.memo` + 局部输入态 + 虚拟滚动；[writing-page.tsx](../frontend/src/client/writing/writing-page.tsx) `localStorage` 500ms 防抖；[citation-format.ts](../frontend/src/client/citation-format.ts) 粘性正则消除 $O(N \cdot L)$ 切片。

---

## 四、验收门禁与验证命令

| 阶段 | 功能与契约回归 | 实测性能验收门槛 |
| --- | --- | --- |
| **Stage 1** | `mvn -f backend/pom.xml test` 全绿 | 论文首页 `< 110ms`（0 磁盘排序），无 PG JIT 尖峰，认证 0 查库 |
| **Stage 2** | `WorkspaceTest`、`PaperJobHistoryHttpTest`、Playwright 覆盖直通解析发布，UI/API 零残留 `PUBLISH`/`READY` | 单张 A800 连续 20 篇真实 PDF 吞吐 **≥ 35 pg/s（≥ 16×）**，首篇 `< 9s`，重复 PDF `< 10ms`，Java 入库堆峰值 `< 20MB` |
| **Stage 3** | 18.3 万篇论文只读对账脚本断言物化状态/期刊/因果统计 **0 差异**；全量单测+集成测试全绿 | 论文首页 `< 2ms`、因果筛选 `< 2ms`、向量统计 `< 1ms`、期刊汇总 `< 0.5ms`、关键词搜索 `< 5ms`、OpenAlex 500 篇导入 `< 200ms`、1 万篇匹配 `< 10s` |
| **Stage 4** | `VectorRestAdaptersTest`、`VectorHttpTest`；与 `sit_chunks_v3` 存量余弦相似度 ≥ 0.99999 | 100 篇端到端向量化稳定 **45–53 chunks/s**，`legacyBlocks` `< 30ms`，`VECTOR_SYNC` 提速 **≥ 5×** |
| **Stage 5** | `pytest causal-engine/tests`、`CausalGraphHttpTest`、`CausalExtractionHttpTest` + 20 篇回放等价校验 | 因果抽取 16 并发吞吐 **≥ 15×**、无效 LLM 调用降 ≥ 30%，单篇发布增量更新 `< 10ms` |
| **Stage 6** | `ClientWorkspaceHttpTest`、`npm --prefix frontend run build`、`npm --prefix frontend run test:browser` | 首屏 JS（gzip）降 **≥ 50%**，写请求 0 额外 `/api/csrf`，Overview 请求 `7 → 1~2`，千节点图谱与审核弹窗 **≥ 55fps** |

### 原子 Commit 清单
1. `docs: add ADR-0007 streaming parse-publish, revise ADR-0002/0003, update glossary and OpenAPI`
2. `perf(runtime): enable full C2 JIT, HTTP compression, HikariCP 24 + PG session tuning, auth/asset caching`
3. `feat(db): V15 migration dropping PUBLISH/READY/latest_parse_id and adding core indexes`
4. `perf(mineru): single-A800 shared vlm-server + multi-worker router + cv2/ZIP_STORED L1/L2 patch`
5. `refactor(fulltext): unified async PARSE streaming pipeline with SHA-256 dedup (remove PUBLISH/READY)`
6. `feat(db): V16 migration materializing paper/journal/causal/job projections and tsvector GIN`
7. `perf(read): rewrite paper/journal/fulltext/overview/export queries against materialized projections`
8. `perf(jobs): split job executors with O(1) claim queue and batch audit/ZIP/preflight`
9. `perf(openalex): streaming single-pass snapshot import and batched title-first matching`
10. `perf(vector): base64 embedding, vLLM tuning, legacyBlocks fix, and decoupled pipelining`
11. `perf(vector): Milvus gRPC binary insert and overflow-free parallel VECTOR_SYNC`
12. `perf(causal-engine): in-process asyncio workers, resident STW matrix, fix schema/empty/retry bugs`
13. `perf(causal): incremental edge index updates, cached revision, batched publish and SSE runner`
14. `perf(client): remove read FOR UPDATE locks, index-friendly enricher, async poll runner`
15. `perf(frontend): route code-splitting, CSRF/AbortController/polling hygiene, 60fps graph & review`
