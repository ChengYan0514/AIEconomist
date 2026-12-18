# 上游来源与适配范围

来源：[Paperflow PR #2](https://github.com/ChengYan0514/paperflow/pull/2)。原提交
`2b14a0755bc76a34a18eb13f4e786ced2b2a66b2`、
`20804eaa3c12862fb1ea1ca73ba6822a17b4e2ce`、
`6f822017cb513604c4a9b778b13f75697bafead2` 已保留原哈希并合入集成分支。

接入使用原始 Python 处理函数，新增 `platform_entry.py` 作为任务适配入口，
保留提取 prompts 和标准词表。与上游的修复差异：

- `insert_data/pipeline_db.py`：将提前 return 移出循环，定义空 CSV 返回。
- `insert_data/init_database.py`：修正连接模块，禁用默认删表重建；平台使用独立 Flyway 命令。
- `requirements.txt` 与 `requirements.lock.txt`：修复依赖文件格式，补齐 scikit-learn 并固定验证环境。
- `scripts/common.py`：关闭 SDK 重试，由任务客户端统一处理外呼预占、重试与兼容降级。
- `scripts/map.py`：按任务读取或初始化 STW 归一化矩阵，并分块计算映射。向量不完整或缓存校验失败时按预算恢复或报告错误。

- `schemas/stage1_response_schema.json`：对齐提示词的 `null_effect`，读取时兼容旧拼写。

适配器负责受控路径、请求计数、原始调用结果检查、阶段检查点和 typed JSON 产物；
任务领取与数据库写入属于 Java。旧的 CSV CLI 入口保留。

阶段检查点通过执行指纹和输入摘要校验。每篇论文的模型配置、预算、日志和产物均独立，
并可通过常驻工作进程池或独立子进程运行。子进程限制科学计算线程数。历史库的重复关系与
主键生成差异由 Java 发布及 Flyway 迁移处理。


上游 dataset/ 和 llm/ 为样本及运行产物，保留于源码与历史，但不属于生产执行包。
部署、模式与验证命令以仓库 [运维与配置手册](../../docs/operations-and-config-handbook.md) 与 [causal-engine/README.md](../README.md) 为准。
