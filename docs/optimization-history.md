# AI Economist / Paperflow v2 全栈优化记录（Phase A–H）

> 整理于 2026-12-18，覆盖全栈性能优化与「解析即发布」改造（Phase A–H，提交 `1105468` 至 `0432602`，数据库基线主库 V19 / 因果库 V2）。此处保留改造时的记录与性能样例。现行操作请查[运维手册](operations-and-config-handbook.md)和[配置字典](configuration-reference.md)。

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

## 2. 历史调优样例

仅用于对照当时的实验参数。部署版本和补丁指纹需按当前镜像、权重和配置重新核验，切换前同步核对页面保存的地址。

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

### 模板 B：当时的 A800 实测配置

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
