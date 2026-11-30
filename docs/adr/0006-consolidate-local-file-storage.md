# 收口本地文件存储为单一根目录

- Status: accepted（延续 [ADR 0004](0004-consolidate-paper-and-openalex-tables.md)，局部修订 [首版设计](../design.md) 与 [管理端规格](../spec.md) 的双目录存储约定）

## 背景

项目初期为了与旧平台（`paperflow-admin-platform`）并行期间保持历史数据只读，将本地文件存储拆分为只读的 `PAPERFLOW_LEGACY_STORAGE`（旧版 `DATA_ROOT`）与可写的 `PAPERFLOW_STORAGE`（新版目录）两套根目录，并在 `/api/system-status` 中暴露 `CURRENT_STORAGE` 与 `LEGACY_STORAGE` 两个依赖探针。

随着旧平台彻底下线（[ADR 0004](0004-consolidate-paper-and-openalex-tables.md)），继续维护两套物理目录增加了部署与文件管理负担，且历史目录（如 `/data/dataset`）顶层仅包含 `openalex/`、`original/`、`output/`、`paperflow/`，与新版写入的 `originals/<uuid>/`、`parsed/<uuid>/`、`imports/<uuid>/` 互不冲突。

## 决策

1. **统一为单一本地存储根目录 `PAPERFLOW_STORAGE`**：后端仅维护单个 `paperflow.storage` 根路径（向后兼容回退 `${PAPERFLOW_STORAGE:${PAPERFLOW_LEGACY_STORAGE:${DATA_ROOT:var/paperflow}}}`），历史相对路径与新版相对路径均在该根目录下解析，部署默认直接指向历史数据目录（如 `/data/dataset`）。
2. **保留 UUID 子目录与数据库 `legacy` 语义**：新写入原件、解析产物与导入暂存包继续存放在 `originals/<uuid>/`、`parsed/<uuid>/`、`imports/<uuid>/`，保证原件替换与重解析不覆盖旧版本；`v2_paper.legacy`、`v2_parse_artifact.legacy` 与 `Paper.usesLegacyFile()` 继续保留，用于历史论文约束和回退读取历史 7 张 `block*`/`text_file` 全文表。
3. **系统状态探针合并为 `STORAGE`**：`/api/system-status` 将 `CURRENT_STORAGE` 与 `LEGACY_STORAGE` 合并为单个读写探针 `STORAGE`（「文件存储」），同步更新 OpenAPI 契约与前端系统状态页。

## 影响

- 迁移切换前需将既有 `var/paperflow/{originals,parsed,imports}` 同步到目标 `PAPERFLOW_STORAGE` 目录，确保已登记的新版原件与解析产物可读。
- `.env` 与 `.env.example` 仅保留一个存储路径变量 `PAPERFLOW_STORAGE`，减少配置项与认知成本。
