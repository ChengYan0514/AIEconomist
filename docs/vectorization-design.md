# 论文全文向量化功能开发方案（精简高性能版）

> 文档状态：核心数据模型与算法设计基线（V14）。后续 Phase E 增强（V18 `v2_vector_write_attempt` 未发布前缀恢复、可选 Base64 嵌入编码与 Milvus gRPC Upsert、有界流水线等）以 [数据库现状](database.md#v18-未发布向量写入恢复) 和 [运维与配置手册](operations-and-config-handbook.md) 为准。
>
> 适用项目：AI Economist / Paperflow v2

[术语表](../GLOSSARY.md) · [数据库现状](database.md) · [OpenAPI 契约](openapi.yaml) · [ADR 0003](adr/0003-causal-engine-http-sidecar.md) · [ADR 0004](adr/0004-consolidate-paper-and-openalex-tables.md) · [ADR 0005](adr/0005-client-host-and-external-capability-engines.md)

## 一、目标功能与核心架构决策

完整保留所有业务用例：单篇/批量全文向量化、强制重算与失败重试、论文向量状态筛选/详情/概览、移除论文向量、存量对账同步、正文混合试搜，以及服务配置与依赖诊断。论文可向量化前提为**拥有已发布全文（`PUBLISHED`）且未归档**；OpenAlex 匹配仍是独立步骤。

| 决策维度 | 精简高性能约定 | 相比旧方案省去的复杂度 |
| --- | --- | --- |
| **数据库表变更（≤ 2 张）** | 仅**新建 `v2_paper_vector`（1 张）** + **扩展 `v2_job.kind` 约束（1 张）**。`v2_paper`、`v2_job_item`、`v2_role`、`v2_runtime_setting` **零 DDL 变更**。 | 砍掉 `v2_vector_generation` 表、砍掉 `v2_job_item` 新索引、砍掉 `v2_role` 权限扩展。 |
| **零侵入失效判定** | `v2_paper_vector` 记录 `snapshot_hash`（基于 `v2_paper` 的原件修订、发布解析 ID、来源、年份、DOI 计算）。查询与检索时与当前值即时比对自动判定 `STALE`。 | **0 行**侵入 `PaperService` / `FullTextService` 写事务，杜绝漏改写路径。 |
| **无代次原子切换与清理** | 每次写入生成 8 位随机十六进制 `run_tag`，切片主键为 `{paper_id}:v3:{run_tag}:{index:06d}`；PostgreSQL 用 `vector_version` 单列乐观锁（CAS）原子切换 `chunk_prefix`，旧切片异步执行 **1 次 Milvus 前缀过滤删除**（失败时仅置 `cleanup_pending=true` 兜底重试）。 | 砍掉 `STAGING / PUBLISHED / RETIRED` 多代次状态机、90 秒等待队列、逐主键拼装删除、删除后强一致复核与清理游标。 |
| **跨论文流水线执行** | 独立向量化执行器**批量领取 64 篇 `v2_job_item`**，采用「批量 SQL 拉全文 → 多线程并行切块 → 跨论文攒批并发调 Embedding → 跨论文 500 条批量 `upsert` → 单事务 `unnest` 批量提交」四级流水线，取消逐篇强一致回查。 | 消除单篇串行、N+1 / `OFFSET` 全文扫描、GPU 空窗与每篇 Milvus 强一致屏障，吞吐提升 **50x–100x+**。 |
| **零外部文件兼容探针与对账** | 嵌入兼容探针直接从目标 Milvus 集合抽样 8–12 条存量 `(text, dense_vector)` 现场重编码校验余弦相似度（≥ 0.995）；存量对账采用 16 并发 `Eventually` 轻量扫描 + `unnest` 5,000 行/事务批量认领。 | 砍掉 `PAPERFLOW_VECTOR_PROFILE_DIR`、静态基线文件、历史清单生成与维护；18 万篇对账从 **6–12 小时压至 15–30 秒（> 500x）**。 |
| **权限复用** | 向量化/重算/移除/对账复用 `FULL_TEXT_IMPORT`（系统管理员与数据维护员已默认持有，依赖 `JOB_READ`）；查看状态/概览用 `PAPER_READ`；试搜正文用 `PAPER_READ + CONTENT_READ`；服务配置与探针用 `SYSTEM_MANAGE`。 | 零 `v2_role` 迁移与角色管理页面改动。 |

> 检索边界：一期试搜由 Paperflow Java 后端统一鉴权并按当前 `chunk_prefix` 与 `snapshot_hash` 过滤。生产启用新写入前，仍需确认其他直连 `sit_chunks_v3` 的下游消费者已知晓物理清理为异步执行。

## 二、PostgreSQL 极简契约（Flyway V14，共涉及 2 张表）

### 2.1 表结构变更

1. **新建 1 张表：`v2_paper_vector`**（每篇论文至多 1 行，全库 18.3 万行仅 ~15MB，常驻 `shared_buffers`）：

```sql
CREATE TABLE v2_paper_vector (
    paper_id        varchar(255) PRIMARY KEY REFERENCES v2_paper (paper_id),
    state           varchar(16)  NOT NULL CHECK (state IN ('INDEXED', 'FAILED', 'REMOVED')),
    source          varchar(16)  CHECK (source IN ('PLATFORM', 'LEGACY')),
    vector_version  bigint       NOT NULL DEFAULT 1 CHECK (vector_version > 0),
    chunk_prefix    varchar(128),
    chunk_count     integer      NOT NULL DEFAULT 0 CHECK (chunk_count >= 0),
    snapshot_hash   varchar(32)  NOT NULL,
    content_hash    varchar(32),
    collection_name varchar(128) NOT NULL,
    model_name      varchar(128),
    cleanup_pending boolean      NOT NULL DEFAULT false,
    last_error      text,
    vectorized_at   timestamptz,
    updated_at      timestamptz  NOT NULL DEFAULT now(),
    CHECK ((state = 'INDEXED') = (chunk_prefix IS NOT NULL AND chunk_count > 0 AND source IS NOT NULL))
);

CREATE INDEX v2_paper_vector_state_idx   ON v2_paper_vector (state, updated_at DESC);
CREATE INDEX v2_paper_vector_cleanup_idx ON v2_paper_vector (updated_at) WHERE cleanup_pending;
```

2. **修改 1 张表：`v2_job`**（仅放宽 `kind` 检查约束）：

```sql
-- 删除原 kind check 约束后重建：
ALTER TABLE v2_job ADD CONSTRAINT v2_job_kind_check
    CHECK (kind IN ('ORIGINAL_IMPORT', 'PARSE', 'PUBLISH', 'METADATA', 'MATCH', 'VECTORIZE', 'VECTOR_SYNC'));
```

- **`v2_job_item` 零 DDL 变更**：已有的部分唯一索引 `v2_job_one_active_paper_stage (kind, paper_id) WHERE paper_id IS NOT NULL AND state IN ('QUEUED', 'RUNNING') AND kind <> 'ORIGINAL_IMPORT'` 自动覆盖 `VECTORIZE` 单篇去重；`VECTOR_SYNC` 提交时将单项的 `paper_id` 固定写为集合名（如 `'__SYNC__:sit_chunks_v3'`，`v2_job_item.paper_id` 无外键），天然实现同集合全局单活，且不会污染任意真实论文的处理记录。
- **`v2_runtime_setting` 零 DDL 变更**：复用现有 JSONB 配置存储增加 `vector` 区块。

### 2.2 零侵入 `snapshot_hash` 与 6 种展示态

`snapshot_hash` 由 `v2_paper` 自身字段确定性计算（SQL 与 Java 统一格式）：

```sql
md5(
    p.file_revision::text || '|' ||
    COALESCE(p.published_parse_id::text, '') || '|' ||
    COALESCE(p.source_id, '') || '|' ||
    COALESCE(p.publication_year::text, '0') || '|' ||
    COALESCE(btrim(p.doi), '')
)
```

列表（`GET /api/papers`）、详情（`GET /api/papers/{id}/vector`）与概览（`GET /api/vector/overview`）共用同一 SQL 投影，按优先级自上而下判定（其中 `is_published` 为 `p.published_parse_id IS NOT NULL OR (p.file_revision = 0 AND p.legacy_status = 'PUBLISHED')`）：

| 优先级 | 展示态 | 判定条件 |
| --- | --- | --- |
| 1 | `VECTORIZING` | 未归档、已发布全文，且 `v2_job_item` 存在 `kind = 'VECTORIZE' AND state IN ('QUEUED', 'RUNNING')`（走 `v2_job_one_active_paper_stage` 索引）。 |
| 2 | `STALE` | `v.state = 'INDEXED'` 且（已归档、非已发布全文、集合名变更，或 `v.snapshot_hash <> current_snapshot_hash`）。 |
| 3 | `PREREQUISITE_MISSING` | 已归档或非已发布全文（且不满足上一条）。 |
| 4 | `INDEXED` | `v.state = 'INDEXED'` 且未归档、已发布全文、`v.collection_name = 当前集合` 且 `v.snapshot_hash = current_snapshot_hash`。 |
| 5 | `FAILED` | `v.state = 'FAILED'` 且 `v.snapshot_hash = current_snapshot_hash`（快照变更后旧失败自动退出展示）。 |
| 6 | `UNINDEXED` | 其余满足前置条件的论文（含 `v` 不存在、`v.state = 'REMOVED'` 或旧快照失败）。 |

> 说明：
> - 若已 `INDEXED` 的论文执行 `force=true` 重算失败，保留 `v.state = 'INDEXED'` 及原 `chunk_prefix` / `chunk_count` 不变，仅更新 `last_error` 与 `updated_at`，确保线上检索不中断，详情页和任务中心均可查失败原因。
> - 论文归档时立即在展示态变为 `STALE` 且检索不可见；若未经任何正文/元数据修改即恢复归档，由于 Milvus 切片与 `snapshot_hash` 仍完全匹配，自动恢复为 `INDEXED`，避免无意义重复消耗 GPU。

## 三、Milvus 集合、切片标识与零代次清理

沿用 Milvus `sit_chunks_v3` 集合 schema（`VarChar` 长度按 UTF-8 字节校验；`paper_id` 超过 64 字节报 `PAPER_ID_TOO_LONG`）：

| 字段 | 集合约束 | 平台写入规则 |
| --- | --- | --- |
| `chunk_id` | `VarChar(256)` 主键，`autoId=false` | 平台写入：`{paper_id}:v3:{run_tag}:{index:06d}`（`run_tag` 为 8 位随机小写十六进制，单篇至多 1,000,000 块）；历史存量：`{legacy_work_id}:v3:{index:06d}`。三段与四段结构天然隔离。 |
| `work_id` | `VarChar(64)` | 平台写入 `paper_id`；历史存量沿用对账确认的原值。 |
| `source_id` / `doi` / `publication_year` | `VarChar(128)` / `VarChar(512)` / `Int64` | 出版来源、规范化 DOI（缺失为空串）、发表年份（缺失为 0）。 |
| `section_title` / `text` | `VarChar(2048)` / `VarChar(65535)` | 章节标题（摘要为 `abstract`，按 Unicode 字符截断）；纯文本（≤ 60,000 UTF-8 字节）。 |
| `dense_vector` / `sparse_vector` | `FloatVector(2048)` COSINE / `SparseFloatVector` BM25 | 归一化 2048 维稠密向量（`float[]` 直接流式序列化）；请求省略 `sparse_vector`，由 Milvus `text_bm25_emb` 自动生成。 |
| `block_seq` | `Array<Int64>` 容量 2 | `[startBlockSeq, endBlockSeq]`。 |

### 并发安全与极简清理（无代次表）

1. **重算原子切换**：执行阶段读取当前 `expected_version = COALESCE(v.vector_version, 0)`，新批次以随机 `run_tag` 写入 `{paper_id}:v3:{run_tag}:*`（旧切片保持可检索）。写齐后在短事务内按 `vector_version = expected_version` 执行 CAS 更新：切换 `chunk_prefix`、`chunk_count`、`snapshot_hash`、`content_hash` 并递增 `vector_version`。
2. **CAS 冲突保护**：若执行期间论文被编辑、归档或人工移除，CAS 更新行数为 0，执行器不切换指针，并立即发 1 次 Milvus 删除 `filter: 'chunk_id like "{paper_id}:v3:{run_tag}:%"'` 回收自身写入的未发布切片。即使进程异常崩溃，未提交的 `run_tag` 切片因不匹配 `v2_paper_vector.chunk_prefix`，对检索 **100% 不可见**。
3. **旧切片与人工移除清理**：
   - **重算成功后**：异步执行 1 次 Milvus `entities/delete`，按 `chunk_id like "{old_chunk_prefix}%"` 精确删除平台旧切片（仅 `old_source = 'PLATFORM'` 时执行；可合并同批多篇的 `OR` 表达式一次提交）。
   - **人工移除（`DELETE /api/papers/{paperId}/vector`）**：短事务内锁行，置 `state = 'REMOVED'`、`chunk_prefix = NULL`、`chunk_count = 0`、`vector_version = vector_version + 1`、`cleanup_pending = (old_source = 'PLATFORM')` 并写审计。事务提交后检索立即不可见；随后对平台切片执行 1 次 Milvus `entities/delete`（`filter: 'work_id == "{paper_id}" and chunk_id like "{paper_id}:v3:%"'`，同步清扫任何残留的未发布 `run_tag` 切片），成功后置 `cleanup_pending = false`。历史 `LEGACY` 记录仅取消 Paperflow 检索资格，不删物理切片。
   - **失败兜底**：一个 30 行的轻量定时任务每分钟扫描 `WHERE cleanup_pending = true LIMIT 100`，重试 Milvus 前缀删除直至成功。

## 四、嵌入兼容与配置（零外部部署文件）

### 4.1 实时抽样兼容探针

沿用 `Qwen3-Embedding-8B`（默认 `http://127.0.0.1:18004/v1`，别名 `qwen3-embed-8b`，固定 2048 维）。查询稠密指令模板固定为 `Instruct: Given a scholarly search query, retrieve relevant passages from research papers.\nQuery: {query}`，文档切片与 BM25 均直接输入原文。

- **实时回放校验（替代静态基线文件）**：探针从当前配置的 Milvus 集合中直接抽样 8–12 条存量切片（`entities/query`，`limit: 12`，`outputFields: ["chunk_id", "text", "dense_vector"]`，`consistencyLevel: "Eventually"`），用当前 Embedding 服务单批重编码其 `text`、做维数/有限值/非零范数校验与 L2 归一化，逐条计算与存量 `dense_vector` 的余弦相似度，要求全部 **≥ `0.995`**。
- **空集合回退**：若目标集合尚无数据（如隔离测试集合），探针校验集合 schema（`dense_vector` 2048 COSINE + `sparse_vector` BM25 函数）与 Embedding 响应维数（2048）及范数合法性。
- **缓存**：按 `(baseUrl, model, collectionName)` 在内存缓存探针通过状态 10 分钟，修改服务配置时立即清空缓存；所有常规嵌入响应仍执行维数与有限值校验。

### 4.2 配置分层

| 层级 | 配置项 | 规则 |
| --- | --- | --- |
| 部署绑定（环境变量） | `MILVUS_URI`、`MILVUS_USER`、`MILVUS_PASSWORD`、`MILVUS_COLLECTION_NAME` | 启动时绑定（兼容密码成对包装引号）；**不再需要 `PAPERFLOW_VECTOR_PROFILE_DIR`**。 |
| 运行时服务配置（DB 优先，环境变量兜底） | `PAPERFLOW_VECTOR_ENABLED`、`VECTOR_EMBEDDING_BASE_URL`、`VECTOR_EMBEDDING_MODEL`、`VECTOR_EMBEDDING_DIM`（固定 2048）、`VECTOR_EMBEDDING_API_KEY` | 存入现有 `v2_runtime_setting`，密钥沿用 `SecretBox` 加密。关闭时禁止新提交、执行、试搜与对账，允许查询状态、执行移除与兜底清理。 |
| 性能与切块调优（均带合理默认值） | `PAPERFLOW_VECTOR_CLAIM_BATCH_SIZE`（64）、`PAPERFLOW_VECTOR_EMBED_BATCH_SIZE`（64）、`PAPERFLOW_VECTOR_EMBED_CONCURRENCY`（4）、`PAPERFLOW_VECTOR_UPSERT_BATCH_SIZE`（500）、`PAPERFLOW_VECTOR_UPSERT_CONCURRENCY`（2）、`PAPERFLOW_VECTOR_SYNC_CONCURRENCY`（16）、`PAPERFLOW_VECTOR_CHUNK_TARGET_CHARS`（2200）、`PAPERFLOW_VECTOR_CHUNK_OVERLAP_CHARS`（300）、`PAPERFLOW_VECTOR_TIMEOUT`（`PT5M`） | 校验 `0 ≤ overlap < target ≤ 2600`。 |

## 五、高性能切块与跨论文向量化流水线

### 5.1 切块规则（与目标一致，零 N+1 读取）

- **批量拉取正文**：不再通过 `FullTextService` 按论文分页 `OFFSET` 查询（$O(N^2)$）。新增批量查询方法，**1 次 SQL** 按 `parse_id = ANY(?)` 读取整批新版论文的 `v2_content_block`，**1 次 SQL** 按 `file_id = ANY(?)` 读取整批历史论文的 `block` 及关联题注表，按 `(paper_id, sequence)` 升序在内存中分组。
- **块过滤与分节**：
  - `title / section_title / heading`：结束前节并更新标题；`Abstract` 规范为 `abstract`；遇 `References / Bibliography`（含数字编号前缀）停止收录。
  - `text / paragraph / list / list_item / abstract`：清洗多余空白后纳入当前节，保留块序号。
  - `table / image / figure / equation / interline_equation`：收录 ≥ 20 字符的有效题注或文字，跳过纯路径。
  - `discarded / reference / references / header / footer / page_number / page_footnote / footnote`：跳过。
- **纯内存 `TextChunker`**：按节在目标长度（2200 字符）附近的块/句/词边界切分，保留重叠（300 字符）与精确 `[startBlockSeq, endBlockSeq]`，单块硬上限 2600 字符 / 60,000 UTF-8 字节；少于 120 字符的节尾在允许时并入前块并去重重叠段。对有序切片流式计算 MD5 `content_hash`。

### 5.2 四级跨论文流水线（50x–100x 吞吐提升核心）

现有常规 `JobWorker` 的领取 SQL 增加 `AND i.kind NOT IN ('VECTORIZE', 'VECTOR_SYNC')`，确保大批量向量任务不阻塞解析、发布与匹配。独立的 `VectorJobWorker` 按如下流水线运行：

1. **批量领取（1 次 SQL 领 64 篇）**：
   使用 `FOR UPDATE OF i SKIP LOCKED LIMIT 64` 一次领取最多 64 个 `QUEUED` 的 `VECTORIZE` 任务项，租期 180 秒（单批远超需求，减少 64 倍领取事务与锁竞争）。
2. **批量校验 + 并行切块 + 快速跳过（CPU 并行）**：
   1 次 SQL 批量加载这 64 篇论文的 `v2_paper` + `v2_paper_vector` 快照与正文块；在 4 线程 CPU 池中并行切块并计算 `snapshot_hash` / `content_hash`：
   - 校验未通过（归档、非已发布、`paper_id > 64B`、正文为空）→ 直接归入本批 `FAILED` 列表。
   - `force = false` 且已 `INDEXED` 且集合、模型、`snapshot_hash`、`content_hash` 全部一致（或已对账 `LEGACY` 且 `snapshot_hash` 一致）→ 直接归入本批 `SKIPPED` 列表。
3. **跨论文攒批并发嵌入 + 原始 `float[]` 零装箱（GPU 饱和）**：
   将本批待编码论文的所有切片打平进入有界队列，跨论文按 `EMBED_BATCH_SIZE`（默认 64 条）攒满整批，通过共享 `java.net.http.HttpClient`（HTTP Keep-Alive / HTTP/2）保持 **`EMBED_CONCURRENCY`（默认 4）个并发在途请求**，让 GPU 持续满载、消除逐篇串行空窗。
   向量直接解析为原始 `float[2048]` 并原地 L2 归一化（相比 `List<Double>` 减少 ~6 倍堆内存与 GC 压力）。单批 5xx/超时重试 2 次；若遇 4xx 数据异常则自动二分降级至单篇隔离，避免单篇脏数据拖垮整批。
4. **跨论文批量 `upsert` + 单事务批量提交（DB 与 Milvus 减负 100x）**：
   - 将编码完成的切片跨论文攒满 `UPSERT_BATCH_SIZE`（默认 500 条），流式序列化写入 Milvus `entities/upsert`（2 并发），校验 HTTP 200 + `code == 0` + `upsertCount == batch.size()`。**取消逐篇强一致主键回查**（Milvus `upsert` 返回成功即完成 WAL 落盘，强一致查询屏障是百倍性能杀手）。
   - 单篇所有切片落库后进入本批待提交队列，最后在 **1 个短 PostgreSQL 事务**内通过 `unnest` 批量完成：
     - 乐观 CAS 更新 `v2_paper_vector`（校验未归档、当前 `snapshot_hash` 未变、`vector_version` 未变）；
     - 批量更新 `v2_job_item` 终态（`SUCCEEDED` / `SKIPPED` / `FAILED`）；
     - 写入审计事件。
   - 事务提交后，异步批量删除本次重算淘汰的平台旧前缀切片与 CAS 冲突产生的未发布切片。

## 六、极速存量对账（`VECTOR_SYNC`，500x 提速）

彻底移除外部历史清单文件，直接以 PostgreSQL `v2_paper` 与 Milvus `sit_chunks_v3` 实时对账（全程只读 Milvus）：

1. **单活保护**：`POST /api/vector/sync` 创建 `kind = 'VECTOR_SYNC'` 的 `v2_job` 与 1 条 `paper_id = '__SYNC__:{collection}'` 的 `v2_job_item`；重复提交直接命中唯一索引并返回正在运行的 `jobId`。
2. **两级极速探测（16 并发 + `Eventually` + 仅拉轻量标量）**：
   - 从 `v2_paper` 游标分页读取候选论文（未归档、`PUBLISHED`、且 `v2_paper_vector` 尚无记录的论文，每页 2,000 篇），构造候选键（优先 `paper_id`，历史论文补充 `matched_work_id`）。
   - 启动时探测 `work_id` 是否具备 Milvus 标量索引：
     - **索引直查路径（首选，推荐对 `work_id` 建 `INVERTED` 索引）**：按每批 200 篇、16 并发调用 Milvus `entities/query`（`filter: 'work_id in [...]'`，`outputFields: ["chunk_id", "work_id", "source_id", "publication_year"]`，`consistencyLevel: "Eventually"`，`limit: 16384`，触顶时自动二分批次）。仅拉回几十字节标量而非 11KB 文本+向量，网络载荷降 **200 倍**。
     - **无索引主键探针回退路径**：先以 1,000 篇/批、16 并发走主键索引探测 `{key}:v3:000000` 迅速筛出已入库论文，再按主键批量分片拉取其 `chunk_id` 与首块元数据，全程不触发全表扫描。
3. **内存完整性与归属校验**：
   按候选键聚合切片，验证：
   - 索引 `0..N-1` 连续无缺块；
   - 仅命中唯一候选归属且同一历史 `work_id` 无跨论文冲突；
   - 首块 `source_id` / `publication_year` 与 `v2_paper` 不矛盾（或缺失项允许补齐）。
   冲突、缺块、未命中分别累加统计，不修改原状态。
4. **批量 `unnest` 入库**：每 2,000–5,000 篇执行 **1 次** `INSERT INTO v2_paper_vector (...) SELECT ... ON CONFLICT (paper_id) DO NOTHING`（严格保留已有 `INDEXED` / `FAILED` / `REMOVED` 记录），同步在 `v2_job_item.result` 更新进度检查点（已扫描、已认领、未命中、归属冲突、缺块、耗时）。18 万篇全库对账可在 **15–30 秒**内完成。

## 七、混合检索与权限

`POST /api/vector/search` 要求 `PAPER_READ` 和 `CONTENT_READ`：

- **输入校验**：`query` 非空且 ≤ 2,000 字符；`topK` 默认 10（范围 1–50）；可选 `sourceId`、`yearFrom`、`yearTo`（校验年份顺序与长度）。
- **Milvus 混合检索**：调用 `entities/hybrid_search`，稠密分支使用带查询指令的归一化 2048 维向量查询 `dense_vector/COSINE`，稀疏分支使用原始 `query` 查询 `sparse_vector/BM25`，两路附带相同的 `source_id` / `publication_year` 标量过滤表达式，以 `RRF(k=60)` 融合。首次候选取 `max(50, 5 * topK)`，过滤不足时最多扩至 500 条并标记 `candidateLimitReached`。
- **毫秒级单次主键校验**：提取候选中的去重论文/作品键集合（通常 20–50 个），在 PostgreSQL 执行 **1 次主键/唯一键批量查询**（`v2_paper LEFT JOIN v2_paper_vector`，`< 2ms`），在内存中逐条校验：
  1. 论文未归档且为 `PUBLISHED`；
  2. `v.state = 'INDEXED'`、`v.collection_name = 当前集合` 且 `v.snapshot_hash = current_snapshot_hash`；
  3. 命中切片的 `chunk_id` 以 `v.chunk_prefix` 开头。
- 无需二次回查正文块表，直接返回 `paperId`、标题、作者、`fileRevision`、`publishedParseId`、章节标题、命中文本、起止块序号与融合分数。

## 八、HTTP 与前端契约（功能 100% 保持）

同步更新 `docs/openapi.yaml` 与 `docs/api.md`，沿用 `ApiErrors` 统一错误响应：

| 方法与路径 | 权限 | 请求与响应约定 |
| --- | --- | --- |
| `POST /api/jobs` | `FULL_TEXT_IMPORT`（`VECTORIZE`） | 新增 `kind=VECTORIZE`，`force` 默认 `false`，支持单篇、批量及来源/年份范围选目标（上限 10,000 篇）。 |
| `GET /api/jobs/{jobId}/items`、`POST /api/jobs/{jobId}/retry` | `JOB_READ` / `FULL_TEXT_IMPORT` | 支持查看和重试 `VECTORIZE` 与 `VECTOR_SYNC`；成功项记录切片数，对账项记录汇总统计。 |
| `GET /api/papers` | `PAPER_READ` | 新增 `vectorStatus` 筛选；返回增加 `vectorStatus`、`vectorChunkCount`、`vectorizedAt`（仅有效 `INDEXED` 返回后两项，否则为 `null`）。 |
| `GET /api/papers/{paperId}/vector` | `PAPER_READ` | 返回展示态、来源（`PLATFORM / LEGACY`）、切片数、集合名、模型、维度（2048）、向量化时间、最近错误及清理状态。 |
| `DELETE /api/papers/{paperId}/vector` | `FULL_TEXT_IMPORT` | `202 Accepted`，立即取消检索资格并触发平台切片清理；历史批次返回已取消检索状态。 |
| `GET /api/vector/overview` | `PAPER_READ` | 返回各展示态计数与 Milvus 集合切片总数（Milvus 不可用时保留库内计数，切片统计返回 `null`）。 |
| `POST /api/vector/sync` | `FULL_TEXT_IMPORT` | `202 Accepted`，返回 `jobId`；已有运行中对账任务时直接返回该 `jobId`。 |
| `POST /api/vector/search` | `PAPER_READ` + `CONTENT_READ` | 返回经发布状态与前缀校验的混合检索命中列表。 |
| `GET / PUT /api/service-settings` | `SYSTEM_MANAGE` | 增加 `vector` 配置区块（开关、地址、模型、只读维度 2048、加密 API Key）。 |
| `POST /api/service-settings/test/vector-embedding`、`POST /api/service-settings/test/milvus` | `SYSTEM_MANAGE` | 实时抽样校验嵌入兼容基线（≥ 0.995）、集合 schema 与连通状态。 |
| `GET /api/system-status` | `SYSTEM_MANAGE` | 增加 `MILVUS`、`VECTOR_EMBEDDING` 探针与向量配置摘要。 |

前端界面保持不变：服务配置页增加向量区块与双探针；系统状态页增加依赖探针与概览；论文库增加向量状态筛选、列表标记、批量提交、概览/对账/试搜入口；论文详情展示向量面板及带确认的重算/移除操作（明确提示历史切片仅取消 Paperflow 检索）；任务中心增加全文向量化与存量对账类型。

## 九、后端精简职责（~10 个聚焦类，代码量减半）

遵循 `AGENTS.md` 边界约定（`adapters → 用例 → model`，类 ≤ 200 行，方法 ≤ 40 行），核心集中在 `com.paperflow.vector` 与薄适配器：

| 包与类 | 职责 |
| --- | --- |
| `vector/model/`（2–3 个 record/enum） | `VectorStatus`、`TextChunk`、`PaperVectorRecord`、`VectorException`（统一由 `ApiErrors` 翻译）。 |
| `vector/TextChunker` | 纯函数式分节、重叠切分、Unicode/UTF-8 上限控制与 `content_hash` 计算（零外部依赖，极易单测）。 |
| `vector/VectorPipeline` | 四级跨论文向量化流水线（批读 → 并行切块 → 并发攒批嵌入 → 批量 `upsert` → 批量 CAS 提交与异步清理）。 |
| `vector/VectorSyncService` | 16 并发轻量存量对账与 `unnest` 批量认领。 |
| `vector/VectorSearchService` | 混合检索编排、单次批量主键校验与 `overview`。候选归属由 `VisibleVectorHits` 校验，移除与清理由 `VectorRemoval` 和 `VectorCleanup` 负责。 |
| `vector/VectorJobWorker` | 独立有界定时执行器：批量领取 `VECTORIZE`（64 篇/批）与单活执行 `VECTOR_SYNC`，与常规 `JobWorker` 彻底隔离。 |
| `adapters/vector/MilvusRestClient` | 薄封装 Milvus REST v2（`upsert`、`delete`、`query`、`hybrid_search`、`describe/stats`），原始 `float[]` 流式序列化。 |
| `adapters/vector/EmbeddingRestClient` | 并发 OpenAI `/embeddings` 客户端、原始 `float[2048]` 校验与 L2 归一化、Milvus 实时抽样兼容探针。 |
| `adapters/persistence/vector/VectorMapper`（+ XML） | 单表 `v2_paper_vector` 批量 CAS 读写、批量拉全文块、概览聚合与检索主键校验。 |
| `adapters/web/VectorController` + `main/VectorConfiguration` | REST 端点暴露与 Spring 集中依赖装配。 |

## 十、性能对比与验收清单

### 10.1 关键路径性能对比

| 场景 | 原方案瓶颈 | 本方案优化 | 预期加速比 |
| --- | --- | --- | --- |
| 10,000 篇批量向量化 | 并发 1 逐篇串行 + 逐篇强一致回查 + 5 万次 PG 事务 + `OFFSET` 扫块 | 64 篇批领 + 跨论文 GPU 4 并发攒批 + 500 条批量 `upsert` 无强一致回查 + 156 次批量事务 | **50x–100x+**（~4 小时 → 2–5 分钟，仅受 GPU 算力上限约束） |
| 18 万篇存量对账 | 单线程 500 PK/批强一致查询 + 重算 18 万篇正文摘要 | 16 并发 `Eventually` 轻量标量查询（流量降 200x）+ 5,000 篇/事务 `unnest` 入库 | **> 500x**（6–12 小时 → 15–30 秒） |
| 混合检索 DB 校验 | 多表关联 `v2_vector_generation` + 校验正文块表 | 单次主键 `ANY(?)` 查询 + 内存比对 `chunk_prefix` / `snapshot_hash` | **20x–50x**（DB 耗时 < 2ms） |
| 列表 / 概览查询 | 关联多表并解析 `v2_job_item` JSONB 快照 | 单表 `v2_paper_vector` + 走现有 `v2_job_one_active_paper_stage` 索引 | **20x–50x** |

### 10.2 分阶段验收

1. **契约与迁移**：验证 Flyway V14 仅新建 `v2_paper_vector`、仅修改 `v2_job.kind` 约束；同步更新 `docs/database.md`、`docs/openapi.yaml`、`docs/api.md`、`.env.example` 与 `scripts/check_env.py`。
2. **领域单测（TDD）**：覆盖分节、References 截断、2600 字符 / 60,000 字节上限、重叠去重、块序号、`content_hash`、`snapshot_hash` 自动 `STALE`、重算失败保旧检索。
3. **适配器与隔离集合测试**：验证原始 `float[]` 归一化、Milvus BM25 函数整行批量 `upsert`、前缀过滤 `delete`、抽样 ≥ 0.995 兼容探针、COSINE + BM25 RRF 混合检索。
4. **并发与故障集成测试**：覆盖批内单篇坏数据隔离、运行中归档/移除触发 CAS 拒写并回收未发布切片、`cleanup_pending` 兜底重试、大量向量任务排队不阻塞常规任务、`PAPER_READ` 无 `CONTENT_READ` 无法试搜。
5. **全量验证与上线**：执行 `mvn -f backend/pom.xml test`、`npm --prefix frontend run build`、`python3 scripts/check_env.py --repo-only`；生产启用前先在只读模式运行兼容探针并核验 `work_id` 标量索引，小批量放量后再全量开启。
