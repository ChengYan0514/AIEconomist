# 本地文件与目录退役

[操作手册](operations-and-config-handbook.md) · [配置字典](configuration-reference.md) · [单根目录决策](adr/0006-consolidate-local-file-storage.md) · [解析缓存决策](adr/0007-atomic-parse-publish-and-cache.md)

**按数据库、论文文件、因果运行目录分别制定备份策略。** 主库和可选的独立事实库保存业务记录，论文根目录保存原件与解析结果，因果引擎工作目录保存运行状态及限期产物。另行保管主密钥，按需备份 Milvus、共享挂载和用户自己保留的草稿。只复制仓库会漏掉仓库外的文件，重新拉取代码也不会恢复被 Git 忽略的 `var/`。

## 从页面检查

在「系统管理 → 存储管理」查看当前实例的绝对路径。页面按固定目录读取权限、文件系统类型和容量，Linux 上还读取本进程挂载表。容量表示整个文件系统，未统计目录大小、文件数量和数据库引用。缺失的新版目录可能尚未使用，历史目录或挂载缺失应结合下文的只读检查确认。其他进程的位置是部署参考。

## 论文根目录

下文用 `R` 表示 Java 最终使用的根目录。按 `PAPERFLOW_STORAGE` → `PAPERFLOW_LEGACY_STORAGE` → `DATA_ROOT` → `var/paperflow` 取首个已定义值。在生产设置单一绝对路径，例如 `/data/dataset`。相对路径以 **JVM 工作目录** 为基准，从根目录运行 JAR 与在 `backend/` 内运行的结果可能不同。两个旧变量只参与回退，不会同时搜索两个盘。

| 相对 R 的路径 | 内容与来源 | 保留和清理 |
| --- | --- | --- |
| `originals/<uuid>/<论文ID或original>.<pdf或xml或html>` | 单篇上传、ZIP 导入或替换的原件。数据库 `v2_paper.original_path` | 长期保留，替换另建 UUID，归档不搬文件。旧修订未必有当前指针 |
| `imports/<初始导入任务UUID>/batch.zip` | ZIP 预检原包，任务项 `input.archive` 跨重试链复用 | 待确认、排队、运行和已确认的失败项可能依赖它。由应用清理可确认无引用的包，归属不明保留 |
| `parse-staging/<parse_id>/` | 流式解包或复制缓存的工作目录 | 需与 parsed 同一文件系统以原子移动，暂存盘可用空间不足 2 GiB 暂缓解析 |
| `parsed/<parse_id>/` | `structured_content.json`、可选 `markdown.md`、图片等。可能有 `middle_json.json`，新版还有 `.paperflow-manifest.json`、`.paperflow-blocks.jsonl`、`.paperflow-writer` | 整目录连隐藏文件备份。`v2_parse_artifact` 登记相对路径，`v2_parse_cache` 指向产物。缓存复用会生成独立目录 |
| `.status-*.tmp` | 系统状态 STORAGE 探针的写入和回读测试 | 正常检查后立即删除。通过只说明根目录可写可读，不能证明历史子挂载在线 |
| `original/papers/openalex/` | 历史 OpenAlex 原件 | 核查共享挂载与原件引用 |
| `output/papers/openalex_rs/` | 历史 OpenAlex 全文与图片 | 按 `text_file.file_path` 保留 |
| `output/papers/openalex/` | 另一个共享挂载检查点 | 与上行分开管理，先确认挂载归属与实际引用 |

`parse-staging/` 与 `parsed/` 由同一清理器扫描。仅处理 UUID 子目录，要求写入标记超过 24 小时、能取得独占锁且产物表无目录或文件路径引用。旧目录缺标记时会跳过。**24 小时是孤立目录的宽限期**，已登记产物没有这项到期限制。不要单独移除隐藏文件，也不要把 `parsed/` 当作可整体重建的临时缓存。

依据为 [文件适配器](../backend/src/main/java/com/paperflow/adapters/files/)、[导入包判定](../backend/src/main/resources/mapper/JobMapper.xml)、[全文路径与历史图片拼接](../backend/src/main/resources/mapper/FullTextMapper.xml)。历史图片路径以 `openalex/` 或 `paperflow/` 开头时直接相对 R 读取，其他图片通常相对 `text_file.file_path` 所在目录。新版图片相对 `v2_parse_artifact.storage_path`。

## 独立工作目录

仓库相对路径均以项目根为基准。[Compose](../compose.yaml) 中只有因果引擎将可写业务目录挂载到宿主机。

| 位置 | 写入内容 | 管理办法 |
| --- | --- | --- |
| 宿主 `var/causal-engine/` ↔ 容器 `/data/causal-engine/` | 引擎工作根，下称 W | Compose 固定绑定。迁移须改挂载源、排空任务、停旧引擎、保留目录和权限后重建。每个 W 仅由一个实例管理 |
| 直接启动 Python 时 `causal-engine/var/` | 非容器模式默认 W | 在 Python 进程环境设置 `CAUSAL_ENGINE_WORK_DIR`。只在根 `.env` 增加同名行不会更改 Compose 挂载 |
| `W/runs/<engine_run_id>/` | `input.csv` 含论文内容，另有 `runtime_config.yaml`、`profile.json`、`state.json`、`usage.json`、`.checkpoints/`、`raw/`、`cleaned/`、`stage0_*`、`stage1_*`、请求及响应、`final_claims.csv`、`mapped_results.csv`、`result.json`、错误和 `worker.log` 等 | 关系键为 `v2_causal_run.engine_run_id`。限制访问，需长期审计的产物提前归档。默认 168 小时，**提交新运行时**扫描，按 finishedAt 清理成功、失败或取消且不活跃的运行，空闲时可能保留更久 |
| `W/stw_cache/<指纹>.f32` 与 `.lock` | STW 归一化向量矩阵和进程锁，按需生成 | 可重建，独立于 runs 保留期。停引擎后再清理，重建会消耗模型调用预算 |
| `var/services/qwen3-embed-8b.log` 和 `.pid` | [嵌入脚本](../scripts/services/qwen3-embed.sh) 后台运行日志和 PID | 可用 LOG_FILE 和 PID_FILE 覆盖。先核实运行进程再清理 PID，日志按需轮转。脚本也查 `/root/servers/embeddings/` 下同名旧文件 |
| Java 临时目录中的 `paperflow-vector-*.chunks` | [切片缓冲](../backend/src/main/java/com/paperflow/vector/VectorChunkBuffer.java) 超预算时落盘，关闭时删除 | 查 JVM 的 `java.io.tmpdir`。Multipart 上传还可能用 Servlet 临时目录，项目未指定独立路径 |
| MinerU 容器临时目录 | [多进程监管器](../scripts/mineru/supervisor.py) 创建 `paperflow-mineru-<随机串>/{vlm,router,worker-N/uploads}`、可选 `sample.zip`，就绪标记 `/tmp/paperflow-mineru-ready` | 两种模式均未挂载持久结果卷，单进程内部路径由镜像决定。重建前排空远端任务 |
| 浏览器站点 localStorage | `aie.client.writing.draft.v2:<用户名>` 草稿、`aie.client.writing.handoff:<用户名>` 引文交接，以及主题、表格密度、侧栏偏好 | 按浏览器和站点保存，清站点数据或换域名会影响读取。下载的导出文件位置由浏览器决定 |

**只读输入**包括本地模型默认目录 `/root/servers/embeddings/Qwen3-Embedding-8B`、多进程脚本及 `/samples` 样例挂载、`causal-engine/engine/scripts/stw_labels.csv`、prompts、schemas 和 [算法模板](../causal-engine/engine/config.yaml)。Java 构建时打包 STW。Python 可通过进程变量 `CAUSAL_ENGINE_CONFIG` 另选模板。[prepare_config](../causal-engine/engine/platform_entry.py) 会重写其中的 Windows 项目根、dataset 和 llm 输入输出路径，HTTP 任务实际写到 W 下各运行目录。不要为模板旧路径创建目录。

OpenAlex 快照导入通过数据库读取，全文向量写入 Milvus。应用未设置本地向量库目录，也未给 Java 配置固定日志文件。终端重定向、容器日志驱动、外部模型缓存和数据库数据盘由各自部署管理。`backend/target/`、`frontend/dist/` 是构建产物，生产可能直接使用它们。

## 核对与退役

1. 先核对运行实例、启动目录和挂载。下面的 R 请替换为实际绝对路径。`findmnt` 用来发现子挂载，不能只看顶层磁盘空间。

```bash
R=/data/dataset
python3 scripts/check_env.py --check-paths
find "$R" -mindepth 1 -maxdepth 1 -printf '%f\n'
findmnt -rn -o TARGET,FSTYPE | awk -v root="$R" '$1 == root || index($1,root"/") == 1'
docker inspect "$(docker compose ps -q causal-engine)" --format '{{range .Mounts}}{{println .Source .Destination}}{{end}}'
```

2. 在目标主库业务 schema 只读统计。按需下钻到第二、三级，含归档记录。大表查询安排在低峰。不同列可能指向同一目录，行数不能相加当文件数。

```sql
BEGIN READ ONLY;
SELECT current_schema();
WITH paths(src, p) AS (
    SELECT 'original', original_path FROM v2_paper
    UNION ALL SELECT 'artifact', storage_path FROM v2_parse_artifact
    UNION ALL SELECT 'content', content_path FROM v2_parse_artifact
    UNION ALL SELECT 'markdown', markdown_path FROM v2_parse_artifact
    UNION ALL SELECT 'historical', file_path FROM text_file
)
SELECT src, split_part(p, '/', 1) AS top_dir, count(*)
FROM paths WHERE p IS NOT NULL GROUP BY 1, 2 ORDER BY 1, 2;

SELECT state, count(*) FROM v2_job_item
WHERE kind = 'ORIGINAL_IMPORT' AND input ? 'archive' GROUP BY state;

SELECT count(*) AS engine_runs FROM v2_causal_run WHERE engine_run_id IS NOT NULL;
COMMIT;
```

3. 进一步核对 `block_image`、`block_table`、`block_equation` 和 `v2_content_block` 的 `image_path`，导入重试链、旧系统、共享盘、人工导出及外部 ETL。未发现引用只能列为退役候选。空的 `imports/` 与 `parse-staging/` 仍是现役路径。
4. 迁移前暂停写入并排空任务，保留数据库与文件的一致备份。新旧目录按相对路径比对大小和 SHA-256，核验挂载、隐藏文件、属主和权限。先隔离已确认的旧副本，记录原位置、恢复方法和保留期限。**不要移动或清空挂载点来做试验**。
5. 切换 R 后重启 Java，分别抽查历史和新版原件、全文图片、批量导入与解析复用。因果目录另查历史下载和新运行。验证失败先停止新写入，核对切换后的新增数据，再恢复旧路径和同一时点的数据。保留期结束且确认无其他消费者后才退役。
