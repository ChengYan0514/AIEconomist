# 配置字典

[回到操作手册](operations-and-config-handbook.md) · [本地存储](local-storage.md) · [模板](../.env.example)

当前值和修改入口见「系统管理 → 配置总览」。查变量可直接搜索全名。按模块查 [基础部署](#基础部署) · [服务配置](#服务配置) · [解析](#解析) · [向量化](#向量化) · [因果](#因果) · [客户端](#客户端)。表中列出模板全部变量，默认值取自程序，具体部署可能已覆盖。空表示未设置，建议省略该行，显式空值可能阻断回退。`PT10S` 为 10 秒，`PT5M` 为 5 分钟，`PT1H` 为 1 小时。

## 基础部署

以下均为后端启动参数，改根 `.env` 或部署环境后重启 Java。带「必填」的行对应 `check_env.py` 校验的模板未注释项，主库完整 URL 可替代其中四项。即便程序有默认值，也建议显式指定生产目标。

| 变量 | 程序默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_DB_HOST` | localhost | 必填，主库主机。模板填 127.0.0.1 |
| `PAPERFLOW_DB_PORT` | 5432 | 必填，主库端口 |
| `PAPERFLOW_DB_NAME` | openalex | 必填，主库库名 |
| `PAPERFLOW_DB_SCHEMA` | widi_chengyan | 必填，业务表和 Flyway 目标 schema |
| `PAPERFLOW_JDBC_URL` | 拼接上述四项 | 整条 JDBC 覆盖，明确指定 currentSchema |
| `PAPERFLOW_DB_USER` | paperflow | 必填，主库用户 |
| `PAPERFLOW_DB_PASSWORD` | 空 | 必填，主库密码 |
| `OPENALEX_DB_SCHEMA` | dataset_20241125 | 必填，主库内 OpenAlex 只读快照 |
| `PAPERFLOW_OPENALEX_SCHEMA` | 回退到上一项 | 优先于上述快照变量，避免同时填写 |
| `PAPERFLOW_STORAGE` | 见下两项 | 必填，论文文件绝对根路径，迁移见[存储清单](local-storage.md) |
| `PAPERFLOW_LEGACY_STORAGE` | 回退到 DATA_ROOT | 旧根名，仅在未设置主变量时接替 |
| `DATA_ROOT` | var/paperflow | 最后兼容入口，默认相对 JVM 工作目录 |
| `PAPERFLOW_SETTINGS_SECRET` | 兼容派生值 | 必填，API Key 加密主密钥，独立生成并单独备份。旧部署先确认派生密钥迁移方案 |
| `PAPERFLOW_ADMIN_USERNAME` | 空 | 首次建管理员，3–50 位字母、数字或 ._- |
| `PAPERFLOW_ADMIN_PASSWORD` | 空 | 首次与用户名配对，至少 12 字符，UTF-8 最多 72 字节 |
| `PAPERFLOW_ADDRESS` | 127.0.0.1 | 后端监听地址 |
| `PAPERFLOW_PORT` | 8095 | 必填，后端 HTTP 端口，另改反向代理或 Vite |
| `PAPERFLOW_SECURE_COOKIE` | false | HTTPS 站点设 true |
| `PAPERFLOW_DB_POOL_SIZE` | 8 | 主库 Hikari 连接上限，扩容前核算所有实例和因果池 |
| `PAPERFLOW_CSV_EXPORT_CONCURRENCY` | 2 | 限制流式 CSV 导出并发 |
| `PAPERFLOW_JOB_DELAY` | 1000 | 毫秒，向量 Worker 调度。常规任务兜底扫描和清理另用 `paperflow.job-fallback-delay`，默认 10000 毫秒 |
| `PAPERFLOW_JOURNAL_CACHE_TTL` | PT15S | 期刊目录缓存时间，不能为负 |

## 服务配置

以下 19 项是管理台「系统管理 → 服务配置」的启动默认值。页面保存会持久化五组，当前 Java 实例随即重读。未保存时才优先考虑在启动环境设默认值。仅改环境需重启 Java，已有页面值仍会覆盖。因果模型和调用上限还会传给容器作默认值，改变容器环境要重新执行 Compose up。

| 变量 | Java 默认 | 管理台字段与限制 |
| --- | --- | --- |
| `PAPERFLOW_MINERU_URL` | http://127.0.0.1:18002 | 端口随单进程端口变量变化。**同时绑定部署版本**，换地址按[切换步骤](operations-and-config-handbook.md#切换-mineru)操作 |
| `PAPERFLOW_MINERU_TIER` | 空 | 解析档位，空用引擎默认，或 flash、basic、standard、advanced |
| `PAPERFLOW_MINERU_TIMEOUT` | PT1H | 每篇解析总超时，页面用秒，10–86400 |
| `PAPERFLOW_CAUSAL_ENABLED` | false | 启用因果抽取，关闭仍可查图谱 |
| `PAPERFLOW_CAUSAL_ENGINE_URL` | http://127.0.0.1:18003 | 因果引擎地址，端口随引擎端口变量变化 |
| `PAPERFLOW_CAUSAL_DEFAULT_MODE` | RAW | 默认入库模式，RAW 或 STANDARDIZED |
| `PAPERFLOW_CAUSAL_MAX_CALLS` | 2000 | 每篇默认调用预算，1–50000。容器名 CAUSAL_MAX_CALLS |
| `CAUSAL_CHAT_BASE_URL` | 空 | 因果对话 API 基址，确保容器可达 |
| `CAUSAL_CHAT_MODEL` | 空 | 对话模型名 |
| `CAUSAL_CHAT_API_KEY` | 空 | 对话凭据 |
| `CAUSAL_ENABLE_THINKING` | false | 是否请求思考模式 |
| `CAUSAL_THINKING_STYLE` | AUTO | 协议选择，另有 THINKING_OBJECT、ENABLE_THINKING、CHAT_TEMPLATE_KWARGS、OLLAMA_THINK、REASONING_EFFORT、NONE |
| `CAUSAL_EMBEDDING_BASE_URL` | 空 | 因果变量映射的嵌入 API 基址 |
| `CAUSAL_EMBEDDING_MODEL` | 空 | 因果嵌入模型名 |
| `CAUSAL_EMBEDDING_API_KEY` | 空 | 因果嵌入凭据 |
| `PAPERFLOW_VECTOR_ENABLED` | false | 启用全文向量化、存量对账与试搜 |
| `VECTOR_EMBEDDING_BASE_URL` | http://127.0.0.1:18004/v1 | 全文嵌入 API 基址，由 Java 调用 |
| `VECTOR_EMBEDDING_MODEL` | qwen3-embed-8b | 全文嵌入模型名 |
| `VECTOR_EMBEDDING_API_KEY` | 空 | 全文嵌入凭据 |

API Key 留空沿用已存值，显式清空才移除。因果引擎独立处理模型参数，Java 在地址与模型齐全或存在密钥时下发对应组。非空请求地址、模型覆盖容器环境，最后回退到 [engine/config.yaml](../causal-engine/engine/config.yaml)。显式清空或下发新地址而无密钥时不会沿用容器旧密钥。切供应商时逐组核对地址、模型与凭据。

## 解析

### Java 解析器

改启动环境，排空任务后重启后端。批量和在途数相互约束，容器 Worker 数另行调整。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_MINERU_DEPLOYMENT_VERSION` | 空 | 提交解析前必设，记录核验过的镜像、权重、补丁和默认档位版本。参与缓存指纹 |
| `PAPERFLOW_MINERU_INSTANCE_ID` | 空 | 远端任务实例标识，默认按地址区分。同址换实例必须更换，同实例重启沿用 |
| `PAPERFLOW_MINERU_BATCH_SIZE` | 1 | 每批 1–16 篇，不能超过在途数 |
| `PAPERFLOW_MINERU_IN_FLIGHT` | 1 | 每个后端在途 1–24 篇 |
| `PAPERFLOW_MINERU_CONNECT_TIMEOUT` | PT10S | 建连，最长 1 分钟 |
| `PAPERFLOW_MINERU_POLL_TIMEOUT` | PT15S | 单次状态查询，最长 5 分钟 |
| `PAPERFLOW_MINERU_TRANSFER_TIMEOUT` | PT10M | 上传和下载，最长 24 小时 |

### MinerU 容器

改根 `.env` 后对目标服务执行 Compose up。除 GPU 和单进程端口外，下列项只作用于 `mineru-multiprocess`。补丁启用前按[质量对照流程](../scripts/mineru/README.md)生成指纹并核验。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_MINERU_GPU` | 0 | 必填，两个服务共用的宿主 GPU 编号 |
| `PAPERFLOW_MINERU_PORT` | 18002 | 必填，单进程宿主端口，也影响 Java 默认地址 |
| `PAPERFLOW_MINERU_MULTIPROCESS_PORT` | 18005 | Router 宿主端口，Java 需显式切 URL |
| `PAPERFLOW_MINERU_WORKERS` | 1 | API Worker 进程数 1–12 |
| `PAPERFLOW_MINERU_WORKER_CONCURRENCY` | 1 | 每进程并发 1–2 |
| `PAPERFLOW_MINERU_STARTUP_SECONDS` | 600 | 启动等待 1–3600 秒，Compose 等待时间另设 |
| `PAPERFLOW_MINERU_SAMPLE_DIR` | ./scripts/mineru | 宿主样例目录，只读挂载至 /samples |
| `PAPERFLOW_MINERU_SAMPLE_PDF` | 空 | 容器内 `/samples/样例.pdf`，部署前试解析 |
| `PAPERFLOW_MINERU_PATCH_COMPACT_JSON` | 0 | 1 取消 JSON 缩进 |
| `PAPERFLOW_MINERU_PATCH_ZIP_STORED` | 0 | 1 无压缩打包 |
| `PAPERFLOW_MINERU_PATCH_OUTPUT_WHITELIST` | 0 | 1 精简产物，省略 middle_json.json |
| `PAPERFLOW_MINERU_PATCH_OPENCV_RESIZE` | 0 | 1 用 OpenCV 缩放，验证识别质量 |
| `PAPERFLOW_MINERU_PATCH_LAYOUT_BATCH` | 0 | 0 保持默认，1–8 指定布局推理批量 |
| `PAPERFLOW_MINERU_PATCH_FINGERPRINT` | 空 | 启用任一补丁时必填，区别于 Java 部署版本 |

## 向量化

均由 Java 启动读取。改动后重启后端，模型和开关另见[服务配置](#服务配置)。切库或换模型前先核对集合结构、向量兼容性和重建计划。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `MILVUS_URI` | http://127.0.0.1:19530 | REST 与 gRPC 共用地址，协议决定是否使用 TLS |
| `MILVUS_DATABASE` | default | Milvus 数据库 |
| `MILVUS_COLLECTION_NAME` | sit_chunks_v3 | 目标集合 |
| `MILVUS_USER` | root | 用户名 |
| `MILVUS_PASSWORD` | 空 | 非空且未设 Token 时组合为用户名和密码 |
| `MILVUS_TOKEN` | 空 | 非空时优先使用 |
| `VECTOR_EMBEDDING_DIM` | 2048 | 固定 2048，管理台只读，其余值启动校验失败 |
| `PAPERFLOW_VECTOR_MILVUS_TRANSPORT` | rest | grpc 仅切换批量 Upsert，查询和删除仍用 REST |
| `PAPERFLOW_VECTOR_EMBEDDING_ENCODING` | float | 可选 base64，先验证服务支持 |
| `PAPERFLOW_VECTOR_TIMEOUT` | PT5M | 嵌入与 Milvus 请求超时，影响清理宽限期 |
| `PAPERFLOW_VECTOR_CLAIM_BATCH_SIZE` | 64 | 领取 1–256 篇 |
| `PAPERFLOW_VECTOR_EMBED_BATCH_SIZE` | 64 | 嵌入每批 1–512 片 |
| `PAPERFLOW_VECTOR_EMBED_CONCURRENCY` | 4 | 嵌入并发 1–32 |
| `PAPERFLOW_VECTOR_UPSERT_BATCH_SIZE` | 500 | 写入每批 1–1000 片 |
| `PAPERFLOW_VECTOR_UPSERT_CONCURRENCY` | 2 | 写入并发 1–16 |
| `PAPERFLOW_VECTOR_SYNC_BATCH_SIZE` | 200 | 对账每批 1–1000 |
| `PAPERFLOW_VECTOR_SYNC_CONCURRENCY` | 16 | 对账并发 1–32 |
| `PAPERFLOW_VECTOR_BUFFER_BYTES` | 134217728 | 各阶段缓冲预算，字节，允许 1–256 MiB，留足临时盘 |
| `PAPERFLOW_VECTOR_CHUNK_TARGET_CHARS` | 2200 | 切块目标字符数，变更会影响内容哈希 |
| `PAPERFLOW_VECTOR_CHUNK_OVERLAP_CHARS` | 300 | 重叠字符数，须满足 0 ≤ 重叠 < 目标 ≤ 2600 |

本地嵌入服务另用 [qwen3-embed.sh](../scripts/services/qwen3-embed.sh) 的进程环境或命令参数。`MODEL_DIR`、`VLLM_BIN`、`SERVED_MODEL_NAME` 指定模型目录、可执行文件和对外模型名。`HOST`、`PORT`、`GPU_MEM`、`MAX_MODEL_LEN` 默认分别为 `127.0.0.1`、`18004`、`0.35`、`8192`。`PID_FILE`、`LOG_FILE` 见[存储清单](local-storage.md)。这些变量不从根模板加载，切换需重启模型服务并核对页面地址。

## 因果

### Java 与事实库

改启动环境后重启后端。**同库省略独立连接项**。独立 URL 优先。只覆盖 schema 且未填主机、端口、库名时，沿用主库 URL 并替换 currentSchema。其他独立连接按下表拼接，哪怕只填了用户也可能指向 localhost。异机建议填写完整 URL 和账号，核对实际目标。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_CAUSAL_JDBC_URL` | 空 | 事实库完整 JDBC URL |
| `CAUSAL_DB_HOST` | 拼接时 localhost | 独立库主机 |
| `CAUSAL_DB_PORT` | 拼接时 5432 | 独立库端口 |
| `CAUSAL_DB_NAME` | 拼接时 openalex | 独立库名 |
| `CAUSAL_DB_SCHEMA` | 拼接时 widi_chengyan | 事实表 schema |
| `CAUSAL_DB_USER` | 主库用户 | 单独设置也会启用独立数据源 |
| `CAUSAL_DB_PASSWORD` | 主库密码 | 只填密码不会启用独立数据源 |
| `CAUSAL_DB_POOL_SIZE` | 6 | 因果连接池上限，同库也创建该池 |
| `PAPERFLOW_CAUSAL_TIMEOUT` | PT1H | 后端请求引擎超时 |
| `PAPERFLOW_CAUSAL_SSE_ENABLED` | true | 进度事件流，false 改为轮询 |
| `PAPERFLOW_CAUSAL_CONCURRENCY` | 2 | 后端并发 1–16，与引擎 Worker 数分开 |
| `PAPERFLOW_CAUSAL_MAX_BATCH_TARGETS` | 500 | 每批目标上限 1–500 |
| `PAPERFLOW_CAUSAL_CACHE_TTL` | PT12H | 图谱读模型内存缓存时长 |
| `PAPERFLOW_CAUSAL_REFRESH_IDLE_MS` | 10000 | 写入空闲等待，1–60000 毫秒，不超过最大等待 |
| `PAPERFLOW_CAUSAL_REFRESH_MAX_WAIT_MS` | 60000 | 持续写入时最大等待，1–60000 毫秒 |

### 引擎容器

排空任务后执行 `docker compose up -d --wait causal-engine`。修改镜像内的算法、提示词或 YAML 后加 `--build`。直接用 Python 启动的参数名及路径见[存储清单](local-storage.md)。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_CAUSAL_ENGINE_PORT` | 18003 | 必填，宿主端口，也影响 Java 默认地址 |
| `PAPERFLOW_CAUSAL_PROFILE_VERSION` | 1 | 容器名 CAUSAL_PROFILE_VERSION，用于健康响应和任务配置快照 |
| `CAUSAL_ENGINE_MAX_WORKERS` | 2 | 同时执行的论文数，至少 1 |
| `CAUSAL_ENGINE_WORKER_MODE` | pool | 常驻进程池，subprocess 每篇独立进程 |
| `CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS` | 3600 | 单篇硬超时，秒 |
| `CAUSAL_ENGINE_RETENTION_HOURS` | 168 | 终态产物保留小时数，最少 1，下次提交时触发清理 |

算法基线在 [engine/config.yaml](../causal-engine/engine/config.yaml)。包括两阶段生成参数、提示词和响应模式文件、映射批量与预热预算。相同地址和模型名下升级嵌入服务时，更新 `models.embedding.service_version` 使 STW 矩阵重新生成。配置快照版本与矩阵缓存键分别管理。

## 客户端

前十项改后端启动环境并重启 Java。最后一项由 Vite 自己读取。

| 变量 | 默认 | 用途与条件 |
| --- | --- | --- |
| `PAPERFLOW_CLIENT_CITATIONS_PROVIDER` | stub | 演示 stub、外部 citations-retrieval-v1 或 standard-v1、关闭 disabled |
| `PAPERFLOW_CLIENT_CITATIONS_ENGINE_URL` | http://127.0.0.1:8000 | 仅两个外部引文驱动使用 |
| `PAPERFLOW_CLIENT_CITATIONS_TIMEOUT` | PT10M | 引文请求超时 |
| `PAPERFLOW_CLIENT_CITATIONS_POLL_INTERVAL` | PT1.5S | 引文轮询间隔 |
| `PAPERFLOW_CLIENT_CITATIONS_MAX_ACTIVE` | 3 | 每用户活跃任务上限 |
| `PAPERFLOW_CLIENT_CITATIONS_CONCURRENCY` | 4 | 全局并发上限 |
| `PAPERFLOW_CLIENT_QA_ENABLED` | false | 仅切换模块目录的即将推出或暂不可用状态 |
| `PAPERFLOW_CLIENT_QA_ENGINE_URL` | 空 | 预留，已绑定但没有调用方 |
| `PAPERFLOW_CLIENT_WRITING_ENABLED` | false | 仅切换模块目录状态，浏览器草稿独立保存 |
| `PAPERFLOW_CLIENT_WRITING_ENGINE_URL` | 空 | 预留，已绑定但没有调用方 |
| `PAPERFLOW_API_TARGET` | http://127.0.0.1:8095 | 在 `frontend/.env.local` 或启动命令中设置，重启 Vite 开发或预览进程 |

## 维护依据

- [application.yml](../backend/src/main/resources/application.yml) 和 [Java 装配](../backend/src/main/java/com/paperflow/main/) 定义启动默认值。[服务配置合并](../backend/src/main/java/com/paperflow/settings/ServiceSettingsService.java)、[向量配置](../backend/src/main/java/com/paperflow/settings/StoredVectorSettings.java) 决定页面覆盖范围。
- [Compose](../compose.yaml)、[因果入口](../causal-engine/app.py)、[客户端装配](../backend/src/main/java/com/paperflow/client/ClientConfiguration.java)、[Vite](../frontend/vite.config.ts) 分别决定各进程读取哪些值。框架通用参数、测试专用变量和容器内部映射不计入模板。
- 新增或移除模板变量时，更新实现、模板、本页和[配置总览清单](../backend/src/main/resources/configuration-catalog.txt)。清单只声明展示范围、归属与读取方式，不参与业务配置覆盖。每个变量用一行，第一列为反引号包裹的全名。运行 `python3 scripts/check_env.py --repo-only` 核对名称。默认值、用途和覆盖行为仍需对照实现与测试。
