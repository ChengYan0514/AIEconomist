# 架构重构进度与接续

分支 `refactor/architecture-v2.1` 从 `a3bd4e9` 创建。用户确认按功能提交、并行执行全部阶段、本地隔离测试。禁止推送、部署、改实际 .env 或操作生产数据。遇到会话中断，先读 AGENTS.md、GLOSSARY.md 和 docs/adr，再核对 `git status`、`git log --oneline a3bd4e9..HEAD` 和未提交差异。保留在途工作，按下列清单从未完成的验收继续。不要重复覆盖已完成的修改。

- [x] 创建分支，隔离基线副本。Java 17、Node 22，前端基线构建通过。
- [ ] 基线测试与关键回归。原有 Java 302 个生产文件、20245 行，TS/TSX 11750 行。包级双向依赖为 paper 与 vector、job 与 original、causal 与 settings。
- [ ] 论文核心读写与列表聚合分离，原件校验及加锁独立于因果库，普通分页按当页作品统计。
- [ ] 任务分派、原件预检与执行、配置和向量边界（jobs）。
- [ ] 因果发布与 SSE、Python 运行管理（causal）。
- [ ] 前端模块拆分和跨页快速抽取回归（ui）。
- [ ] ArchUnit、数据库访问隔离、最终集成测试、架构文档与 ADR。

本次临时环境仅在当前机器有效。基线日志 /tmp/pf-base，隔离 PostgreSQL 端口 55573，数据目录 /tmp/pf-v21pg/data。重启后需先确认临时库仍属于本次测试，无法确认就重新隔离建库。子任务可参考 /tmp/pf-{jobs,ui,causal}.md。独立副本不携带 .env，按 README 设置测试数据库、浏览器和运行环境。最后停止自建测试服务。
