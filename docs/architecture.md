# Paperflow 架构导览

论文管理、任务执行和客户端工作区共用 Spring Boot 进程。React 前端通过 HTTP 和 SSE 访问后端。因果抽取由独立 Python 服务执行。下图表示主要调用路径，持久化实现由应用入口注入。

```mermaid
flowchart LR
  UI[React 工作区] --> Web[HTTP 与 SSE 适配器]
  Web --> Paper[paper 论文管理]
  Web --> Library[library 聚合查询]
  Web --> Jobs[job 提交与查询]
  Jobs --> Runner[租约调度与批量分派]
  Runner --> Handlers[原件导入 / 解析 / 作品关联]
  Handlers --> Paper
  Web --> Causal[causal 抽取与发布]
  Causal --> Engine[Python 抽取服务]
  Paper --> DB[(主库)]
  Library --> DB
  Library --> Facts[(因果事实)]
  Causal --> DB
  Causal --> Facts
```

因果事实可与主库共用数据库，也可独立部署。原件和解析产物的目录约定见[本地文件与备份](local-storage.md)。

## 从用例找代码

后端路径相对于 [com.paperflow](../backend/src/main/java/com/paperflow)。Spring 装配集中在 `main`，客户端装配保留在 [ADR 0005](adr/0005-client-host-and-external-capability-engines.md) 约定的客户端边界内。

| 要完成的事 | 从这里读起 | 关键约束 |
| --- | --- | --- |
| 修改论文、核对版本 | `paper/manage/PaperService` | 核心模型不依赖聚合查询、因果或向量 |
| 浏览、筛选、导出论文 | `library/PaperQueryService`、`PaperQueryStore` | 读写故障语义见 [ADR 0008](adr/0008-paper-core-and-library-queries.md) |
| 导入原件、解析、匹配作品 | `job/JobSubmissions`、`JobTargets`、`JobRunner`、`JobWorker` | 重试和查询分别由 `JobRetries`、`JobQueries` 处理 |
| 扫描旧论文、向量化、检索和删除 | `vector` 下的 `LegacyVectorScan`、`VectorWork`、`VisibleVectorHits`、`VectorRemoval` | 向量任务独立调度，检索结果按可见性过滤 |
| 修改和测试服务配置 | `settings/ServiceSettingsService`、`SettingsUpdate`、`StoredSettingsCodec` | 部分更新、持久化格式和连接探测各自处理 |
| 审核并发布因果结果 | `causal/extraction/CausalPublicationExecutor`、`CausalRunUpdates` | 按运行回执恢复，提交后才发送事件 |
| 更换数据存储 | `adapters/persistence` 下的 `library`、`causal`、`account`、`job`、`vector` 等 | 同步核对 Mapper XML、数据库模型及迁移 |

## 扩展任务与服务

1. 新增可执行任务时，先核对任务类型、HTTP 输入、持久化取值、授权和重试条件。在业务包实现批量 `JobHandler.run`。
2. 在 `main/JobConfiguration` 注册任务类型与处理器的映射。核对 `JobRunner` 的队列容量、心跳和租约回收。历史 `PUBLISH` 记录仅供读取。
3. 为提交、失败、重试和重复领取补充测试。新增外部客户端能力时按 ADR 0005 接到客户端宿主，保留宿主的身份和数据访问边界。

## 发布、恢复和进度

主库保存发布意图。执行器在锁内核对摘要、操作者和更新时间，防止旧尝试确认或释放新意图。事实库在同一事务写入事实和回执，主库随后确认。启动恢复覆盖排队和运行中的记录。跨库中断时按 [ADR 0002](adr/0002-causal-fact-write-boundary.md) 核对回执。

`CausalRunEvents` 在事务提交后通知 `adapters/web/CausalEventHub`。慢连接仍可能延迟发送，但发送期间不持有该事务的数据库锁。客户端引文任务另有回放路径。已结束任务在 MVC 接管事件流前完成历史回放，活跃任务继续异步发送。

[Python 服务](../causal-engine/README.md) 的 `app.py` 负责入口装配。引擎目录内的 `run_api.py` 处理请求，`run_manager.py` 协调状态、执行、事件和文件存储。检查点复制和目录清理移出共享锁，提交触发的过期清理至少间隔五分钟。

## 前端与回归保护

[前端源码](../frontend/src) 按工作流拆分。论文列表、抽屉和历史记录在 `papers`，图谱、审核和抽取在 `causal`。跨页选择保留已选论文快照，当前页有更新时优先使用当前值，提交时由后端重新校验。服务配置、期刊和客户端写作、问答、引文各自维护交互状态。

[ArchitectureTest](../backend/src/test/java/com/paperflow/architecture/ArchitectureTest.java) 随 Maven 测试运行，检查顶层包无环、模型独立、论文核心独立、用例依赖方向、数据库访问位置和 Web 层隔离。它无法验证 SQL 行为或跨库恢复，相关场景需运行独立 PostgreSQL 集成测试。验收范围见[重构报告](architecture-refactoring-report.md)。
