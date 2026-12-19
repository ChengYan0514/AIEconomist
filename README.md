# AI Economist

面向论文数据管理员的工作空间。管理员可以接续旧库中的论文和全文，也可以导入原件、发起 PDF 解析、发布结构化全文及关联 OpenAlex 作品。登录页提供管理端和客户端两个入口。

[按任务改配置](docs/operations-and-config-handbook.md) · [查全部配置项](docs/configuration-reference.md) · [查本地文件与备份](docs/local-storage.md)

[架构导览](docs/architecture.md) · [重构验收报告](docs/architecture-refactoring-report.md)

## 本地启动

需要 JDK 17、Maven、Node.js 22，以及支持 NVIDIA GPU 的 Docker Compose。复制 `.env.example` 到仓库根目录的 `.env`，将 `PAPERFLOW_DB_*` 填成旧项目的实际连接配置，将 `PAPERFLOW_STORAGE` 填成历史文件目录（旧项目的 `DATA_ROOT`），并生成独立的 `PAPERFLOW_SETTINGS_SECRET`。示例里的 `127.0.0.1` 和 `/path/to/…` 要按部署替换。首次启动时填写管理员账号和至少 12 个字符的密码；账号建立后，可从 `.env` 移除初始化密码。可用 `python3 scripts/check_env.py` 校验 `.env` 与 `.env.example` 配置是否完整一致。

从仓库根目录启动 AI Economist 的 MinerU 容器。Compose 使用本机预装模型的镜像 `nsfc-mineru-production:4.1.3-v2`，默认绑定宿主机 GPU 0。

```bash
docker compose up -d --wait --wait-timeout 600 mineru
curl --fail http://127.0.0.1:18002/v1/health
```

提交解析前，在 `.env` 用 `PAPERFLOW_MINERU_DEPLOYMENT_VERSION` 登记已核验的镜像、权重、默认档位和补丁版本。首次解析会加载模型，完成时间可能长于后续请求。

后端默认使用该回环地址。通过 `.env` 的 `PAPERFLOW_MINERU_GPU` 切换宿主机 GPU，通过 `PAPERFLOW_MINERU_PORT` 同步调整 Compose 映射和后端端口。沿用配置时，移除指向旧服务的 `PAPERFLOW_MINERU_URL`。等待在途解析任务完成后，重跑上面的 Compose 命令应用配置。调整端口后还需重启后端，并确认管理台已保存的地址与后端启动地址一致。详见[切换 MinerU](docs/operations-and-config-handbook.md#切换-mineru)。可用 `docker compose logs -f mineru` 查看日志。

从仓库根目录运行以下两个命令，分别启动 API 和前端。

```bash
mvn -f backend/pom.xml spring-boot:run
```

```bash
npm --prefix frontend ci
npm --prefix frontend run dev
```

在浏览器打开 [http://127.0.0.1:5173](http://127.0.0.1:5173)。前端开发服务默认代理到 `127.0.0.1:8095`，可在 `frontend/.env.local` 或启动命令中用 `PAPERFLOW_API_TARGET` 覆盖。若通过 HTTPS 运行，设置 `PAPERFLOW_SECURE_COOKIE=true` 并在同一站点下提供前端与 API。

系统管理员可在「系统管理 → 配置总览」查当前值、来源和修改入口，在「存储管理」核对绝对路径、挂载与可用空间。详见[页面使用方法](docs/operations-and-config-handbook.md#先看当前实例)。

应用首次启动时在已存在的业务 schema 建立 `v2_` 表、读取视图和独立的 Flyway 历史表。旧论文、原件目录、正文和已有关联按需读取。生产切换时，先让旧 Worker 停止接收新任务。[数据库接续约定](docs/adr/0001-use-existing-paperflow-schema.md)

## 任务与输入

- 上传单篇接受 PDF。批量导入接受一个 ZIP，包内有一个 UTF-8 CSV 和对应的 PDF、XML 或 HTML 原件。CSV 必填列为 `source_id,year,paper_title,authors,file_path`。
- 批量导入 ZIP 上限 256 MiB，声明解压体积上限 3 GiB，单个原件上限 100 MiB。预检最多处理 3,000 条记录，列出问题和重复行，确认后导入通过预检的记录。
- 文件解析调用 MinerU 4.1 的 `/v1/tasks`，按文件上传 PDF、轮询并下载结果。网络中断后可重试并继续查询原任务。通过 `PAPERFLOW_MINERU_TIER` 可指定服务支持的解析档位，默认由服务选择。
- 解析成功即发布全文。结构化 JSON 按页入库，保留标题、图表、公式及图片。历史解析产物仍可按旧格式读取。
- 处理目标可由所选论文或一个来源及年份范围确定。每个任务最多 10,000 篇，可用年份缩小范围。
- OpenAlex 元数据由来源选定，并可限制年份。匹配优先使用唯一 DOI，其次使用精确书目。多候选可在任务详情确认。
- 因果图谱与领域分析通过 `v2_causal_edge_index` 与 `v2_causal_snapshot` 预聚合读模型加速查询，原地接续既有 `claim_table` 与 `paper_claim_table`（可通过 `CAUSAL_DB_*` 独立配置因果库）；STW 经济学主题词表固定读取项目内的 `causal-engine/engine/scripts/stw_labels.csv`，不入库。
- 因果抽取默认关闭；启用时运行 `docker compose up -d --wait --build causal-engine`，再在管理台「系统管理 → 服务配置」测试模型并开启抽取，详见 [causal-engine/README.md](causal-engine/README.md)。
- 新版文件按原件修订和解析执行保存。任务中心保留预检、执行和重试记录。

[运维与配置手册](docs/operations-and-config-handbook.md) · [管理端规格](docs/spec.md) · [客户端设计](docs/client-design.md) · [设计系统](docs/design-system.md) · [全文向量化设计](docs/vectorization-design.md)

[数据库文档](docs/database.md) · [管理 API 指南](docs/api.md) · [管理端 OpenAPI](docs/openapi.yaml) · [客户端 OpenAPI](docs/openapi-client.yaml) · [术语表](GLOSSARY.md)

## 验证

```bash
mvn -f backend/pom.xml test
npm --prefix frontend run build
```

为 `PAPERFLOW_TEST_JDBC_URL` 提供独立 PostgreSQL 测试库可启用端到端测试。测试角色需能创建两个测试 schema，账号和密码用 `PAPERFLOW_TEST_DB_USER`、`PAPERFLOW_TEST_DB_PASSWORD` 配置。测试内启动 MinerU 测试服务，覆盖解析失败、重试和全文发布。

浏览器验收需要运行前端和连接独立测试库的后端。论文工作区用例使用 `backend/src/test/resources/legacy.sql` 中的历史数据，测试存储中留空 `original/legacy.pdf`。将 `AIE_BROWSER_USER` 和 `AIE_BROWSER_PASSWORD` 设为测试账号凭证，`AIE_BROWSER_URL` 默认为 `http://127.0.0.1:5173`。

```bash
npm --prefix frontend exec -- playwright-core install chromium
npm --prefix frontend run test:browser
```

也可通过 `CHROMIUM_EXECUTABLE_PATH` 指定已安装的 Chromium。
