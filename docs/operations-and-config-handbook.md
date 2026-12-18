# AI Economist / Paperflow v2 运维、配置与全栈优化手册

> 整理于 2026-12-18，覆盖全栈性能优化与「解析即发布」改造（Phase A–H，提交 `1105468` 至 `0432602`，数据库基线主库 V19 / 因果库 V2）。本文作为长期运维与配置速查手册，记录系统如何使用、各项可选加速开关的开启与回退方式，以及日常排障命令。

相关文档：[README](../README.md) · [业务规格](spec.md) · [术语表](../GLOSSARY.md) · [数据库文档](database.md) · [管理端契约](openapi.yaml) · [客户端契约](openapi-client.yaml) · [MinerU 多进程说明](../scripts/mineru/README.md) · [本地服务脚本](../scripts/services/README.md) · [ADR 0007 解析即发布](adr/0007-atomic-parse-publish-and-cache.md)

---

## 1. 本次大规模优化记录总览

### 1.1 关键业务规则变化（永久生效，不可通过关闭加速开关恢复旧行为）

1. **解析成功即发布（ADR 0007）**
   - 提交 `PARSE` 后，解析产物、内容块、发布指针（`latest_parse_id` 与 `published_parse_id`）、任务结果和审计在同一数据库事务原子提交。
   - 取消单独的 `PUBLISH` 新建入口（接口提交 `PUBLISH` 返回 `400`，`PARSE` 携带 `force=true` 返回 `400`；`force` 仅用于向量化）。
   - 历史 `PUBLISH` 任务、论文处理记录和审计保留只读查询，但不可重试（`canRetry=false`，直接重试返回 `409`）。
   - 活跃（未归档）论文状态收口为 `UNPROCESSED` / `PUBLISHED` / `FAILED` / `UNSUPPORTED`。旧链接 `/papers?status=READY` 仍可打开并展示变更提示。ZIP 导入的 `READY`（待确认）流程不变。
2. **权限边界调整**
   - `PDF_PARSE`（依赖 `JOB_READ`）：自动具备「解析即发布」能力，不再需要 `FULL_TEXT_IMPORT`。
   - `FULL_TEXT_IMPORT`（依赖 `JOB_READ`）：仅用于全文向量化、向量存量对账与移除，不再用于单独发布全文。
   - 正文/原件阅读仍由 `CONTENT_READ` 独立控制。
3. **相同 PDF 自动复用核验缓存**
   - 缓存键为 `(original_sha256, parser_fingerprint)`。原件内容、部署版本及有效解析配置相同时自动复用，不重复调用 MinerU；同论文同修订已发布完全一致产物时返回 `SKIPPED`，跨论文或跨修订则复制到独立 `parsed/<new-uuid>/` 目录并复制内容块。
   - 缓存文件或块损坏时严格报错（`PARSE_CACHE_CORRUPT`），不会静默绕过缓存重算。
4. **安全错误码区分**
   - 写请求缺少或失效的 CSRF Token 统一返回 `403 CSRF_INVALID`（前端自动刷新一次令牌并对可重放请求安全重试一次）；业务权限不足返回 `403 ACCESS_DENIED`（不自动重试）。

### 1.2 分阶段改动与提交记录

| 阶段 | 提交 | 主要优化内容 | 数据库/架构变更 |
| --- | --- | --- | --- |
| **A** | `1105468` | V15 读查询索引、可调连接池、排除 SSE/二进制的文本压缩、请求内 `WorkspaceAccess` 缓存、原件与图片鉴权后 `ETag`/`Range` 与历史文件 `no-store`、`PaperMapper`/`FullTextMapper`/`VectorMapper`/`OpenAlexMapper` 改写、只读游标流式 CSV 导出、新增 `GET/HEAD /api/overview/summary` | `V15__read_query_indexes.sql` |
| **B** | `9802eec` | 按任务类型隔离的执行器队列、`FOR UPDATE SKIP LOCKED` 短事务领取与租约栅栏、提交后唤醒与兜底扫描、ZIP 流式预检与跨重试链原包安全清理、OpenAlex 单次流式快照读取与 DOI 优先 + 标题全候选作者批量匹配 | `V16__job_archive_and_topic_revision.sql` |
| **C1/C2** | `fd9caef` / `e130328` | 原子解析即发布、原件 SHA-256 与配置指纹缓存租约/跨论文独立目录复用/完整性校验、存量 `READY` 幂等迁移 CLI、前端界面/权限/重试确认弹窗同步切换 | `ADR 0007`、`V17__atomic_parse_publish_and_cache.sql` |
| **D** | `6d18b23` | MinerU 批任务协议（唯一提交名与 `file_id` 精确映射、合并轮询、单篇失败隔离、分项网络超时与跨实例检查点隔离）、独立 VLM + 多 Worker + Router 监管部署与 5 个可选补丁指纹校验 | `compose.yaml` 新增 `mineru-multiprocess` profile、`scripts/mineru/` |
| **E** | `191acbd` | 向量化保序批读块、旧向量安全预跳过、单飞配置探测防回填、可选 Base64 嵌入解码、有界流水线与可选 Milvus gRPC Upsert（保留 REST 默认回退）、失败未发布前缀持久化重试清理、对账批量优化 | `V18__vector_write_attempts.sql` |
| **F** | `9994eeb` | 因果同库/独立库统一批量事实发布（死锁/序列化重试、幂等回执与崩溃恢复）、合并防抖读模型刷新协调器、主库与因果库增量投影及自动全量回退 | 修订 `ADR 0002`、主库 `V19__causal_projection_incremental.sql`、因果库 `V2__causal_projection_change.sql` |
| **G** | `25a2461` | 因果引擎 `null_effect` schema 对齐与单层重试、STW 矩阵文件锁缓存与分块矩阵乘法、任务显式上下文隔离与外呼前预算落盘、常驻进程池（保留隔离子进程回退）、`GET /v1/runs/{id}/events` SSE 与 Java 游标重连/旧引擎降级 | 修订 `ADR 0003`、`causal-engine/` |
| **H** | `0432602` | 引文任务无锁 `REPEATABLE READ` 详情读与同样式 TXT/MD 持久化快导、分枝 `UNION` 本地书目补全、锁外单消费者有界队列 SSE、分项超时与健康缓存；前后端 `CSRF_INVALID` 区分与安全重试、全路由与重型模块懒加载（前端主包从 621 kB 降至 277 kB）、`AbortController` 防乱序、后台页签暂停轮询、画布测量缓存、写作草稿按账号隔离防抖与切页落盘 | 更新 `openapi.yaml`、`openapi-client.yaml` |

---

## 2. 系统日常启停速查

所有命令从仓库根目录执行。每次改动 `.env` 后建议先跑一次 `python3 scripts/check_env.py` 校验。

### 2.1 编译与打包（更新代码后执行）

```bash
# 后端打包（需 JDK 17；生产务必使用打包 JAR，不要用 mvn spring-boot:run）
mvn -f backend/pom.xml -DskipTests package

# 前端构建（需 Node.js 22；产出在 frontend/dist/）
npm --prefix frontend ci
npm --prefix frontend run build

# 重建因果引擎镜像（仅改过 causal-engine/ 代码时需要）
docker compose build causal-engine
```

### 2.2 各服务启停与健康检查

| 服务 | 默认端口 | 启动命令 | 停止命令 | 健康检查 / 状态 |
| --- | --- | --- | --- | --- |
| **后端 API** | `127.0.0.1:8095` | `java -Xms4g -Xmx8g -jar backend/target/paperflow-v2-0.1.0-SNAPSHOT.jar` | `Ctrl+C` 或 `systemctl stop` | `curl --fail http://127.0.0.1:8095/api/csrf` |
| **前端开发服务** | `127.0.0.1:5173` | `npm --prefix frontend run dev`（生产用 Nginx 托管 `frontend/dist/`） | `Ctrl+C` | 浏览器访问 `http://127.0.0.1:5173` |
| **MinerU（单进程基线）** | `127.0.0.1:18002` | `./scripts/services/mineru.sh start` | `./scripts/services/mineru.sh stop` | `./scripts/services/mineru.sh status` |
| **MinerU（多进程加速）** | `127.0.0.1:18005` | `docker compose --profile mineru-multiprocess up -d --wait --wait-timeout 660 mineru-multiprocess` | `docker compose --profile mineru-multiprocess stop mineru-multiprocess` | `curl --fail http://127.0.0.1:18005/v1/health` |
| **嵌入模型 (`qwen3-embed-8b`)** | `127.0.0.1:18004` | `./scripts/services/qwen3-embed.sh start --gpu 0 --bg` | `./scripts/services/qwen3-embed.sh stop` | `./scripts/services/qwen3-embed.sh test` |
| **因果引擎 (`causal-engine`)** | `127.0.0.1:18003` | `./scripts/services/causal-engine.sh start`（或 `docker compose up -d causal-engine`） | `./scripts/services/causal-engine.sh stop` | `./scripts/services/causal-engine.sh status` |

> **Nginx 反向代理注意**：若生产使用 Nginx 将 `/api/` 转发到 `127.0.0.1:8095`，请务必对 SSE 端点关闭缓冲（`proxy_buffering off; proxy_read_timeout 3600s;`），避免流式事件被缓存卡住。

---

## 3. 配置优先级与完整配置字典

### 3.1 配置三层优先级（非常重要）

系统配置分三层，优先级从高到低为：

1. **管理台页面配置**（「系统管理 → 服务配置」，加密存于主库 `v2_service_settings`）—— **最高优先级**。一旦在页面保存过 MinerU 地址/档位、向量化地址/开关、因果模型密钥等参数，就会覆盖 `.env` 中对应的第 2 层变量。
2. **仓库根目录 `.env`** —— 部署绑定项（数据库、存储、端口、GPU、加密密钥）以及第 3 层所有性能调优开关都在 `.env` 中配置。
3. **`application.yml` / `compose.yaml` 默认值** —— 未在 `.env` 填写时自动生效。

> **排障口诀**：如果你在 `.env` 里改了 `PAPERFLOW_MINERU_URL`、`PAPERFLOW_VECTOR_ENABLED` 或模型地址却“没生效”，**第一时间检查管理台「系统管理 → 服务配置」页面是否保存过旧值**。

### 3.2 第 1 层：必填与基础设施配置

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PAPERFLOW_DB_HOST` / `PORT` / `NAME` / `SCHEMA` | `127.0.0.1` / `5432` / `openalex` / `widi_chengyan` | PostgreSQL 主库连接信息（也可用 `PAPERFLOW_JDBC_URL` 整条覆盖） |
| `PAPERFLOW_DB_USER` / `PAPERFLOW_DB_PASSWORD` | `paperflow` / 空 | 主库账号密码 |
| `OPENALEX_DB_SCHEMA` | `dataset_20241125` | 只读 OpenAlex 快照 schema |
| `PAPERFLOW_STORAGE` | `var/paperflow` | 本地文件存储根目录（指向真实数据盘如 `/data/dataset`，须保证足够余量） |
| `PAPERFLOW_SETTINGS_SECRET` | **必填** | 加密「服务配置」密钥的主密钥（至少 32 位随机串，切勿随意更换） |
| `PAPERFLOW_ADDRESS` / `PAPERFLOW_PORT` | `127.0.0.1` / `8095` | 后端监听地址与端口 |
| `PAPERFLOW_SECURE_COOKIE` | `false` | 启用 HTTPS 时设为 `true` |
| `PAPERFLOW_MINERU_GPU` | `0` | MinerU 绑定的宿主机 GPU 编号（与 `compose.yaml` 共用） |
| `PAPERFLOW_MINERU_PORT` / `PAPERFLOW_CAUSAL_ENGINE_PORT` | `18002` / `18003` | 单进程 MinerU 与因果引擎宿主机端口 |
| `PAPERFLOW_ADMIN_USERNAME` / `PASSWORD` | 空 | 仅首次空库建管理员账号时填写，建完即可注释掉 |

### 3.3 数据库连接池、导出与调度调优（Phase A & B）

| 变量 | 默认值 | 可选/建议范围 | 说明 |
| --- | --- | --- | --- |
| `PAPERFLOW_DB_POOL_SIZE` | `8` | `8` → `12` → `16` → `24` | 主库 HikariCP 连接池上限。按并发实测逐级上调；出现连接等待或交互变慢则退回上一档 |
| `PAPERFLOW_CSV_EXPORT_CONCURRENCY` | `2` | `1`–`4` | 流式 CSV 导出最大并发数，防止大量导出占满连接池 |
| `PAPERFLOW_JOB_DELAY` | `1000` | 毫秒 | 后台任务轮询基础间隔（新任务提交后会通过事务提交后事件立即唤醒，此值主要作兜底） |
| `PAPERFLOW_JOURNAL_CACHE_TTL` | `PT15S` | ISO-8601 时长 | 期刊目录缓存 TTL（启用实时因果统计时会保证统计口径最新） |

### 3.4 MinerU 解析与多进程/批处理配置（Phase C & D）

#### 后端调用参数（改完需重启后端）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PAPERFLOW_MINERU_URL` | `http://127.0.0.1:18002` | MinerU 服务地址。切换多进程时改为 `http://127.0.0.1:18005`（**若管理台保存过地址须同步修改**） |
| `PAPERFLOW_MINERU_DEPLOYMENT_VERSION` | **空（必须填写！）** | **已核验的部署版本标识**，纳入 `parser_fingerprint` 缓存键。**未填写时提交解析会被拒绝**。镜像、权重、默认档位或补丁开关变化时必须更新此值 |
| `PAPERFLOW_MINERU_INSTANCE_ID` | 空（建议填写） | 区分 MinerU 实例的稳定标识（如 `mineru-single-1` / `mineru-mp-1`），防止跨实例复用远端 `task_id`。同一实例重启沿用原值；换实例或换部署模式时更新 |
| `PAPERFLOW_MINERU_TIER` | 空 | 指定 MinerU 档位，留空由服务默认 |
| `PAPERFLOW_MINERU_BATCH_SIZE` | `1` | 每次远端 `/v1/tasks` 批量提交文件数（范围 `1`–`16`，且不超过 `IN_FLIGHT`） |
| `PAPERFLOW_MINERU_IN_FLIGHT` | `1` | 单个后端实例允许同时在途解析的论文上限（范围 `1`–`24`） |
| `PAPERFLOW_MINERU_CONNECT_TIMEOUT` | `PT10S` | 建连超时 |
| `PAPERFLOW_MINERU_POLL_TIMEOUT` | `PT15S` | 单次状态轮询超时 |
| `PAPERFLOW_MINERU_TRANSFER_TIMEOUT` | `PT10M` | 文件上传/结果包下载传输超时 |
| `PAPERFLOW_MINERU_TIMEOUT` | `PT1H` | 单篇解析总截止时间 |

#### 多进程容器参数（仅 `mineru-multiprocess` 使用，改完需重建该容器）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PAPERFLOW_MINERU_MULTIPROCESS_PORT` | `18005` | Router 映射在宿主机回环地址 `127.0.0.1` 的端口 |
| `PAPERFLOW_MINERU_WORKERS` | `1` | API Worker 进程数（上限 `12`，建议按 `1 → 2 → 4` 逐级实测显存与 CPU） |
| `PAPERFLOW_MINERU_WORKER_CONCURRENCY` | `1` | 单 Worker 并发度（上限 `2`） |
| `PAPERFLOW_MINERU_STARTUP_SECONDS` | `600` | 启动等待总时限（调高时同步调高 `docker compose --wait-timeout`） |
| `PAPERFLOW_MINERU_SAMPLE_DIR` / `SAMPLE_PDF` | 空 | 可选：放一篇样例 PDF，使健康探针在开放流量前先完成真实上传→解析→下载自检 |
| `PAPERFLOW_MINERU_PATCH_COMPACT_JSON` | `0` | 补丁开关 `0/1`：取消 JSON 缩进减小体积 |
| `PAPERFLOW_MINERU_PATCH_ZIP_STORED` | `0` | 补丁开关 `0/1`：结果包用 `ZIP_STORED` 省去 CPU 压缩开销（**已在本机 A800 实测零差异**） |
| `PAPERFLOW_MINERU_PATCH_OUTPUT_WHITELIST` | `0` | 补丁开关 `0/1`：省略 `middle_json.json`，仅保留结构化内容、Markdown 与图片 |
| `PAPERFLOW_MINERU_PATCH_OPENCV_RESIZE` | `0` | 补丁开关 `0/1`：显式尺寸线性缩放改用 OpenCV（须充分质量对比后启用） |
| `PAPERFLOW_MINERU_PATCH_LAYOUT_BATCH` | `0` | 补丁参数 `0`–`8`：`0` 沿用默认，`1`–`8` 覆盖布局推理 batch size |
| `PAPERFLOW_MINERU_PATCH_FINGERPRINT` | 空 | 启用任意补丁时必须填入由 `scripts.mineru.patches` 生成的指纹，不匹配时容器拒绝启动 |

### 3.5 全文向量化与 Milvus 配置（Phase E）

| 变量 | 默认值 | 可选值 / 说明 |
| --- | --- | --- |
| `PAPERFLOW_VECTOR_ENABLED` | `false` | 向量化总开关（受管理台「服务配置」覆盖） |
| `MILVUS_URI` / `MILVUS_DATABASE` / `MILVUS_COLLECTION_NAME` | `http://127.0.0.1:19530` / `default` / `sit_chunks_v3` | Milvus 地址、库名、集合名 |
| `MILVUS_USER` / `MILVUS_PASSWORD` / `MILVUS_TOKEN` | `root` / 空 / 空 | Milvus 鉴权（支持 Token 或 `user:password`） |
| `PAPERFLOW_VECTOR_MILVUS_TRANSPORT` | `rest` | **`rest` \| `grpc`**。设为 `grpc` 后批量 Upsert 改走 Milvus gRPC（复用 `MILVUS_URI` 的地址与 HTTP/HTTPS 明文/TLS 配置），查询/删除仍走 REST；异常时改回 `rest` 即可回退 |
| `PAPERFLOW_VECTOR_EMBEDDING_ENCODING` | `float` | **`float` \| `base64`**。设为 `base64` 后嵌入接口以二进制 float32 Base64 传输（载荷约缩小 75%，已在本机 `qwen3-embed-8b` 实测通过）；若换用不支持 Base64 的模型服务改回 `float` |
| `VECTOR_EMBEDDING_BASE_URL` / `MODEL` / `DIM` / `API_KEY` | `http://127.0.0.1:18004/v1` / `qwen3-embed-8b` / `2048` / 空 | 嵌入模型默认兜底配置 |
| `PAPERFLOW_VECTOR_CLAIM_BATCH_SIZE` | `64` | 向量任务单批领取篇数 |
| `PAPERFLOW_VECTOR_EMBED_BATCH_SIZE` / `EMBED_CONCURRENCY` | `64` / `4` | 单次嵌入切片数与嵌入并发数 |
| `PAPERFLOW_VECTOR_UPSERT_BATCH_SIZE` / `UPSERT_CONCURRENCY` | `500` / `2` | 单次 Milvus Upsert 切片数与写入并发数 |
| `PAPERFLOW_VECTOR_BUFFER_BYTES` | `134217728` (128 MiB) | 预取与网络阶段的字节内存上限 |
| `PAPERFLOW_VECTOR_SYNC_BATCH_SIZE` / `SYNC_CONCURRENCY` | `200` / `16` | 存量向量对账批量大小（如遇到单批压力过大可降至 `80`）与并发数 |
| `PAPERFLOW_VECTOR_CHUNK_TARGET_CHARS` / `OVERLAP_CHARS` | `2200` / `300` | 切块目标字符数与重叠字符数（**不要随意改**，改了会使全量内容哈希变化） |

### 3.6 因果抽取、读模型与 Sidecar 引擎配置（Phase F & G）

#### 后端因果配置

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PAPERFLOW_CAUSAL_ENABLED` | `false` | 因果抽取总开关（关闭时图谱只读查询仍可用） |
| `PAPERFLOW_CAUSAL_DEFAULT_MODE` | `RAW` | 默认入库模式 |
| `PAPERFLOW_CAUSAL_ENGINE_URL` | `http://127.0.0.1:18003` | `causal-engine` Sidecar 地址 |
| `PAPERFLOW_CAUSAL_SSE_ENABLED` | `true` | **`true` \| `false`**。开启后后端通过 `GET /v1/runs/{id}/events` SSE 消费进度并支持游标断线重连；旧版引擎不支持时会自动降级轮询；设为 `false` 强制走轮询 |
| `PAPERFLOW_CAUSAL_CONCURRENCY` | `2` | 后端同时调度给因果引擎的任务并发数 |
| `PAPERFLOW_CAUSAL_MAX_CALLS` / `MAX_BATCH_TARGETS` | `2000` / `500` | 单篇默认外呼预算上限 / 单批次最大论文数 |
| `PAPERFLOW_CAUSAL_REFRESH_IDLE_MS` / `MAX_WAIT_MS` | `10000` / `60000` | 图谱读模型刷新防抖：持续写入最多等 `60s` 触发刷新，空闲 `10s` 提前触发 |
| `CAUSAL_DB_HOST` / `PORT` / `NAME` / `SCHEMA` / `USER` / `PASSWORD` / `CAUSAL_DB_POOL_SIZE` | 留空（同库） / `6` | 仅独立部署因果事实库时填写；留空自动复用主库 |

#### 因果引擎容器参数（`compose.yaml` 中 `causal-engine` 使用，改完需 `docker compose up -d causal-engine`）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CAUSAL_ENGINE_WORKER_MODE` | `pool` | **`pool` \| `subprocess`**。`pool` 为常驻进程池（每进程同时处理 1 篇，超时或清理异常自动回收进程）；若怀疑跨任务隔离问题可切回 `subprocess`（每篇独立子进程） |
| `CAUSAL_ENGINE_MAX_WORKERS` | `2` | 引擎并发 Worker 数（建议从 `2` 起步，受上游 LLM 配额与内存限制） |
| `CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS` | `3600` | 单篇运行硬超时（秒） |
| `CAUSAL_ENGINE_RETENTION_HOURS` | `168` | 引擎产物目录保留时长（小时，默认 7 天） |
| `PAPERFLOW_CAUSAL_PROFILE_VERSION` | `1` | 引擎配置版本号 |

### 3.7 客户端科研工作台配置（Phase H）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PAPERFLOW_CLIENT_CITATIONS_PROVIDER` | `stub` | **`stub` \| `citations-retrieval-v1` \| `standard-v1` \| `disabled`**（默认内置演示模式） |
| `PAPERFLOW_CLIENT_CITATIONS_ENGINE_URL` | `http://127.0.0.1:8000` | 外部引文标注引擎地址 |
| `PAPERFLOW_CLIENT_CITATIONS_TIMEOUT` / `POLL_INTERVAL` | `PT10M` / `PT1.5S` | 引文任务总超时 / 轮询间隔 |
| `PAPERFLOW_CLIENT_CITATIONS_MAX_ACTIVE` / `CONCURRENCY` | `3` / `4` | 单用户活跃引文任务上限 / 全局并发数 |
| `PAPERFLOW_CLIENT_QA_ENABLED` / `WRITING_ENABLED` | `false` / `false` | 问答 / 写作智能体开关及对应 `*_ENGINE_URL` |

---

## 4. 常用场景操作指南（按需查阅）

### 场景 A：把 MinerU 从单进程（18002）切到多进程 + 批处理（18005）

1. **先确认单进程没有在途解析任务**（在「导入与处理」筛选 `文件解析` + `处理中/排队中` 为 0）。
2. **如需开启 `ZIP_STORED` 补丁，生成指纹**（开启哪些补丁就传哪些环境变量，和 `.env` 保持一致）：
   ```bash
   MINERU_PATCH_ZIP_STORED=1 python3 -m scripts.mineru.patches
   # 输出示例：1b40f7bd11e65879b025355994e754fcc86da099e91e16e8e4334fcc47acec2a
   ```
3. **修改 `.env`**（先停掉单进程 `./scripts/services/mineru.sh stop` 腾出 GPU 0 显存）：
   ```bash
   PAPERFLOW_MINERU_WORKERS=2
   PAPERFLOW_MINERU_WORKER_CONCURRENCY=1
   PAPERFLOW_MINERU_PATCH_ZIP_STORED=1
   PAPERFLOW_MINERU_PATCH_FINGERPRINT=1b40f7bd11e65879b025355994e754fcc86da099e91e16e8e4334fcc47acec2a

   PAPERFLOW_MINERU_URL=http://127.0.0.1:18005
   PAPERFLOW_MINERU_INSTANCE_ID=mineru-mp-1
   PAPERFLOW_MINERU_DEPLOYMENT_VERSION=mineru-4.1.3-v2-mp-zipstored
   PAPERFLOW_MINERU_BATCH_SIZE=4
   PAPERFLOW_MINERU_IN_FLIGHT=4
   ```
4. **启动多进程 MinerU 并重启后端**：
   ```bash
   docker compose --profile mineru-multiprocess up -d --wait --wait-timeout 660 mineru-multiprocess
   # 随后重启后端 JAR；如果管理台「系统管理 → 服务配置」保存过 MinerU 地址，请同步改为 http://127.0.0.1:18005
   ```
5. **（可选）扩更多 Worker 前先做真实 PDF 质量对比**：
   ```bash
   python3 -m scripts.mineru.sample http://127.0.0.1:18002 sample.pdf /tmp/base.zip
   python3 -m scripts.mineru.sample http://127.0.0.1:18005 sample.pdf /tmp/cand.zip
   python3 -m scripts.mineru.quality_diff /tmp/base.zip /tmp/cand.zip
   ```
   退出码为 `0`（`MinerU output parity verified`）方可继续扩容。

### 场景 B：开启向量化 Base64 嵌入与 Milvus gRPC Upsert

在 `.env` 中取消注释或添加以下两行，然后重启后端：

```bash
PAPERFLOW_VECTOR_EMBEDDING_ENCODING=base64
PAPERFLOW_VECTOR_MILVUS_TRANSPORT=grpc
```

- 启动本地嵌入服务：`./scripts/services/qwen3-embed.sh start --gpu 0 --bg`
- 回退只需改回 `float` / `rest` 并重启后端，不影响已有切片数据。

### 场景 C：开启因果图谱增量投影（替代每次全量重算）

当前库默认在没有 `causal_projection_change` 表时会自动使用「一致快照全量重建」（安全但大数据量时刷新较慢）。
只要在因果库（同库部署即主库）用表 owner 账号执行一次以下 SQL，之后所有因果发布就会自动记录变更并走增量刷新（缺修订、主题变更或校验不符时仍会自动兜底全量重建）：

```bash
psql -h "$PAPERFLOW_DB_HOST" -p "${PAPERFLOW_DB_PORT:-5432}" \
  -U "$PAPERFLOW_DB_USER" -d "$PAPERFLOW_DB_NAME" \
  -v ON_ERROR_STOP=1 \
  -c "SET search_path TO ${PAPERFLOW_DB_SCHEMA:-widi_chengyan};" \
  -f backend/src/main/resources/db/causal/V2__causal_projection_change.sql
```

### 场景 D：如未来迁移旧备份库遇到历史 `READY` 论文

平时运行不会再产生未归档 `READY` 论文；如果导入历史快照遇到待发布 `READY` 记录，使用内置幂等迁移命令：

```bash
# 1) 只读预演（不写库，导出 JSONL 报告）
java -jar backend/target/paperflow-v2-0.1.0-SNAPSHOT.jar \
  --migrate-ready --migration-user=<管理员用户名> --migration-output=var/ready-preview.jsonl

# 2) 确认无异常后正式应用（可重复执行，第二次为严格无操作）
java -jar backend/target/paperflow-v2-0.1.0-SNAPSHOT.jar \
  --migrate-ready --migration-user=<管理员用户名> --migration-output=var/ready-applied.jsonl --apply
```

### 场景 E：遇到缓存损坏告警（`PARSE_CACHE_CORRUPT`）怎么处理

缓存损坏时系统**故意拒绝自动重算**，以防止静默掩盖磁盘/备份故障：
1. 根据任务项错误信息找到对应的 `parse_id` 与目录 `parsed/<parse_id>/`。
2. 从备份恢复该目录文件（与 `v2_parse_artifact.manifest_sha256` 一致）及 `v2_content_block` 记录。
3. 恢复完成后在任务详情点击「重试失败项」即可正常复用并发布。

---

## 5. 开箱即用的 `.env` 调优模板

### 模板 A：稳妥基线（排障/刚部署时使用）

```bash
PAPERFLOW_DB_POOL_SIZE=8
PAPERFLOW_MINERU_URL=http://127.0.0.1:18002
PAPERFLOW_MINERU_DEPLOYMENT_VERSION=mineru-4.1.3-v2-baseline
PAPERFLOW_MINERU_INSTANCE_ID=mineru-single-1
PAPERFLOW_MINERU_BATCH_SIZE=1
PAPERFLOW_MINERU_IN_FLIGHT=1
PAPERFLOW_VECTOR_EMBEDDING_ENCODING=float
PAPERFLOW_VECTOR_MILVUS_TRANSPORT=rest
PAPERFLOW_CAUSAL_SSE_ENABLED=true
CAUSAL_ENGINE_WORKER_MODE=pool
CAUSAL_ENGINE_MAX_WORKERS=2
```

### 模板 B：高性能推荐配置（本机 A800 已实测验证通过）

```bash
# 数据库与导出
PAPERFLOW_DB_POOL_SIZE=16
PAPERFLOW_CSV_EXPORT_CONCURRENCY=2

# MinerU 多进程（2 Worker + ZIP_STORED）+ 批量提交
PAPERFLOW_MINERU_WORKERS=2
PAPERFLOW_MINERU_WORKER_CONCURRENCY=1
PAPERFLOW_MINERU_PATCH_ZIP_STORED=1
PAPERFLOW_MINERU_PATCH_FINGERPRINT=1b40f7bd11e65879b025355994e754fcc86da099e91e16e8e4334fcc47acec2a
PAPERFLOW_MINERU_URL=http://127.0.0.1:18005
PAPERFLOW_MINERU_INSTANCE_ID=mineru-mp-1
PAPERFLOW_MINERU_DEPLOYMENT_VERSION=mineru-4.1.3-v2-mp-zipstored
PAPERFLOW_MINERU_BATCH_SIZE=4
PAPERFLOW_MINERU_IN_FLIGHT=4

# 向量化 Base64 + Milvus gRPC Upsert
PAPERFLOW_VECTOR_EMBEDDING_ENCODING=base64
PAPERFLOW_VECTOR_MILVUS_TRANSPORT=grpc

# 因果引擎常驻进程池 + SSE
PAPERFLOW_CAUSAL_SSE_ENABLED=true
CAUSAL_ENGINE_WORKER_MODE=pool
CAUSAL_ENGINE_MAX_WORKERS=2
```

---

## 6. 一键回退速查表

遇到任何性能退化或第三方服务兼容问题时，按需单独关闭对应项并重启对应进程即可，无需回滚数据库：

| 出现问题的模块 | 回退配置 | 需要重启的组件 |
| --- | --- | --- |
| MinerU 批处理 | `PAPERFLOW_MINERU_BATCH_SIZE=1`、`PAPERFLOW_MINERU_IN_FLIGHT=1` | 后端 |
| MinerU 多进程 / 补丁 | 排空在途解析 → 停 `mineru-multiprocess` → 启 `./scripts/services/mineru.sh start` → `PAPERFLOW_MINERU_URL=http://127.0.0.1:18002` 并恢复原 `INSTANCE_ID` 与 `DEPLOYMENT_VERSION` | MinerU + 后端 |
| 向量 Base64 编码 | `PAPERFLOW_VECTOR_EMBEDDING_ENCODING=float` | 后端 |
| Milvus gRPC 写入 | `PAPERFLOW_VECTOR_MILVUS_TRANSPORT=rest` | 后端 |
| 向量对账压力大 | `PAPERFLOW_VECTOR_SYNC_BATCH_SIZE=80` | 后端 |
| 因果引擎进程池 | `CAUSAL_ENGINE_WORKER_MODE=subprocess` | `docker compose up -d causal-engine` |
| 因果 SSE 事件流 | `PAPERFLOW_CAUSAL_SSE_ENABLED=false` | 后端 |
| 连接池过高导致 DB 排队 | 调低 `PAPERFLOW_DB_POOL_SIZE=8` | 后端 |

---

## 7. 验收与自检命令清单

后续改代码或调配置后，可用以下命令快速回归：

```bash
# 1) 校验 .env 与 .env.example 一致性
python3 scripts/check_env.py

# 2) MinerU 补丁与部署配置单测
python3 -m unittest discover -s scripts/mineru/tests -p 'test_*.py'

# 3) 因果引擎全量单测（在镜像内运行，含 numpy/sklearn/openai 依赖）
docker run --rm -v "$(pwd)/causal-engine:/app" -w /app paperflow-v2-causal-engine \
  python3 -m unittest discover -s tests -p 'test_*.py'

# 4) 前端类型检查与生产构建
npm --prefix frontend run build

# 5) 后端全量测试（连接独立测试库，切勿指向生产库！）
PAPERFLOW_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:54329/paperflow_test \
PAPERFLOW_TEST_DB_USER=paperflow \
PAPERFLOW_TEST_DB_PASSWORD=paperflow_test \
mvn -f backend/pom.xml test
```
