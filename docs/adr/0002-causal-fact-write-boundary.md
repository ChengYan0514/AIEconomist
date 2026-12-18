# 因果事实表原地共享写入与控制表分离

- Status: accepted（补充并局部修订 [ADR 0001](0001-use-existing-paperflow-schema.md)）

ADR 0001 约定新版只写入 `v2_` 前缀表，但既有因果图谱的事实数据（`claim_table`、`paper_claim_table`）以及发布控制表（`causal_publication_receipt`、`causal_dataset_revision`、可选 `causal_projection_change`）已承载历史因果知识并可能供外部查询共享。我们决定对 ADR 0001 增设明确例外：**因果事实与发布控制表原地接续读写**，同时保留可选 `CAUSAL_DB_*` 独立数据源覆盖（缺省回退 `PAPERFLOW_DB_*`）；**STW 经济学主题词表为固定静态数据，不导入数据库**，由后端与 `causal-engine` 共用项目内的 `causal-engine/engine/scripts/stw_labels.csv`；而**新版因果抽取批次、单篇运行记录及图谱预聚合读模型**全部写入主库 `v2_` 前缀表（`v2_causal_batch`、`v2_causal_run`、`v2_causal_edge_index`、`v2_causal_snapshot`、`v2_causal_paper_stats`、`v2_causal_projection_state`），由 `v2_flyway_schema_history` 管理。

## Considered Options

- **另建隔离的 `v2_claim` / `v2_paper_claim` 表**：保持 `v2_` 边界纯粹，但割裂历史因果数据与外部读侧，需额外迁移或双写合并。
- **直接原地复用旧 `causal_extraction_*` 任务表**：虽可沿用旧任务记录，但强耦合旧版 `bigint created_by`、租约心跳及 4 表调度结构，阻碍新版极简模型设计。
- **引入 Redis 缓存解决图谱与领域分析慢加载**：增加独立有状态基础设施运维负担，且无法消除冷启动穿透与任意筛选组合的全表扫描；改为在主库维护持久化 `v2_` 预聚合读模型并辅以 JVM 进程内缓存。

## Consequences

- 因果库继续使用独立 schema-owner 迁移脚本，应用运行账号不执行运行时 DDL；发布时必须保留 `LEGACY_DUPLICATE_RELATION` 历史重复键防护与以 `run_id` 为幂等键的 `causal_publication_receipt` 校验，同库与跨库走同一条幂等提交路径。
- 正式切换前停用旧平台因果 Worker，避免两套系统同时向因果事实表写入；历史旧抽取任务留在旧表归档，不再于新版续跑。
- 每次发布递增 `causal_dataset_revision` 后后台异步刷新 `v2_causal_edge_index` 与 `v2_causal_snapshot`，重启不丢失预聚合结果，同时提供手动刷新入口兼容外部 ETL 写入。

## 批量发布与恢复

自动发布和人工审核发布都在主库登记发布意图，其中保存运行 ID、载荷摘要、操作者及指标。提交事实前持有论文和运行锁，再次校验全文和作品关联。事实库使用独立的 READ COMMITTED 事务，同库配置也遵循该顺序。按运行和作品加事务锁，批量读取历史关系键并拒绝重复，按哈希有序批量插入标准主张，再通过后续 SQL 取回 ID。证据按原始原因与结果键插入或覆盖。

事实、回执、修订和可选的投影变更记录同事务提交。只有死锁及序列化失败允许有界重试。回执校验载荷摘要，重放返回回执记录的条数。主库确认运行、批次与审计后请求刷新。主库确认失败可从发布意图和回执恢复，因果库不可达时保留在途状态以便重试。

## 读模型刷新

应用分别连接主库与因果库读取输入。因果库使用单个只读 REPEATABLE READ 快照，主库批量读取与主题版本一致的主题。主库原子提交边、作品统计、三类快照和进度，并拒绝基于旧进度或旧主题构建的结果。

增量只消费连续修订，重新聚合受影响主张在所有作品里的证据。全局分布和排名重新从一致性快照计算。主题版本变化、日志缺失、不一致及手动刷新使用全量重建。定期全量重建兼容未更新修订的外部写入。图谱可继续读取已完成的版本。统计查询比较事实修订和主题版本，落后时查询实时事实，无法访问事实时报告不可用。
