# Paperflow 运维与配置手册

[逐项查配置](configuration-reference.md) · [查文件、备份与退役](local-storage.md) · [启动项目](../README.md) · [查看历史优化记录](optimization-history.md)

## 先看当前实例

用系统管理员账号打开「系统管理」。日常先在页面查实际值，查限制和切换步骤时再读手册。

| 入口 | 用法 |
| --- | --- |
| 配置总览 `/configuration-overview` | 按中文用途、变量名或值搜索，点击上方卡片按层筛选，结合模块和来源缩小范围。选「数据库」看哪些服务值覆盖了启动值。选「未采用」看哪些参数被其他入口替代 |
| 服务配置 `/service-settings` | 从总览的「服务配置」链接直达对应组。测试连接，核对五组，再保存。回总览核对值和保存时间。切换 MinerU 还要登记部署版本并保持地址一致 |
| 存储管理 `/storage-management` | 核对论文根目录、新旧子目录、临时目录、挂载点和可用空间。文件系统按本次检查编号，同盘只列一次。查看保留策略及外部部署路径，页面不提供迁移和删除 |
| 系统状态 `/system-status` | 变更后核验服务和根目录读写，再提交小样检查实际流程。依赖探针正常不保证子挂载或解析版本正确 |

**来源怎么读**。配置总览涵盖模板中的 114 项，按职责分成 39 项部署、19 项服务和 56 项调优与可选模块。它展示当前 Java 实例的启动配置和缓存，刷新不会重新读取磁盘文件或强制刷新服务缓存。启动项按页面标明的来源改动，优先处理进程环境、启动命令等更高优先级的设置。能定位时会显示实际导入的 `.env` 绝对路径。外部进程的 21 项需在目标容器或 Vite 进程确认。因果模型还可能受到引擎自身配置的影响。账号、密码和密钥只显示状态，JDBC 地址只展示可安全分离的主机、端口、库及模式。

**路径怎么读**。存储管理按 Java 进程看到的绝对路径检查权限和容量。Linux 可读挂载表时显示实际挂载点。空目录、只读权限或挂载信息都不能单独证明文件完整。具体引用、备份与退役请看[本地存储清单](local-storage.md)。

## 我想改什么

| 目标 | 先去哪里改 | 怎么生效和确认 |
| --- | --- | --- |
| 首次部署，换主库、快照、存储或端口 | 根 `.env` 的[基础部署项](configuration-reference.md#基础部署) | 校验，重启 Java，查「系统状态」，抽查历史文件 |
| 换 MinerU 地址、GPU、单进程或多进程 | [切换 MinerU](#切换-mineru)，涉及容器、Java、页面 | 三处核对后提交小样，检查全文与图片 |
| 调解析档位、总超时 | 「系统管理 → 服务配置」的 MinerU 区域 | 保存，重新打开确认，观察新任务 |
| 开关因果抽取，换模型或 API Key | [配置因果抽取](#配置因果抽取)，先查引擎，再改页面 | 测引擎和模型，用一篇论文验收 |
| 开启全文向量化、换 Milvus | [配置全文向量化](#配置全文向量化)，Milvus 在启动环境，模型在页面 | 测嵌入兼容性和 Milvus，再试搜 |
| 调批量、并发、缓存、超时或产物保留期 | [解析](configuration-reference.md#解析) / [向量化](configuration-reference.md#向量化) / [因果](configuration-reference.md#因果) | 重启读取它的进程或重新应用 Compose |
| 切引文引擎，改前端 API 代理 | [客户端配置](configuration-reference.md#客户端) | 引文改后端启动环境，开发代理改 Vite，分别重启 |
| 查当前值来源或配置未生效 | [排查顺序](#改了没有生效) | 在「配置总览」查来源和覆盖关系，在「存储管理」查路径和挂载 |

## 三层分别由谁管理

| 层 | 日常维护者与入口 | 范围 |
| --- | --- | --- |
| 1 部署 | 运维维护部署环境，本地用根 `.env` | 数据库、存储、主密钥、端口、GPU、解析部署身份 |
| 2 服务 | 系统管理员打开 `/service-settings` | MinerU、因果引擎、对话模型、因果嵌入、全文嵌入共五组 |
| 3 调优与可选模块 | 运维按需在目标进程的环境中覆盖默认值 | 批处理、连接池、Worker、实验补丁、引文驱动和前端开发代理 |

这三层描述修改入口。**只有[页面托管的 19 项](configuration-reference.md#服务配置)存在数据库覆盖**。第 1 层和大部分第 3 层都可写在根 `.env`，无需再维护三份配置文件。程序默认值随版本发布，日常部署不用编辑 Java 或 YAML 源码。建议实际 `.env` 只保留基础项、启用功能所需的条件项、明确偏离默认值的参数。完整备查列表放在模板里。

页面一次保存五组，哪怕只改了一个开关，其他组的当前值也会一起写入 `v2_runtime_setting` 中 `setting_key='service_config'` 的 JSON。API Key 字段加密，地址、模型和开关可直接读取。留空保留密钥，清空有单独选项。页面没有一键恢复环境继承功能，回退时在同一入口恢复已记录的旧值。保存更新当前 Java 实例的缓存，多实例要逐个确认，必要时滚动重启。不要直接修改数据库来切换。

## 首次部署

1. 没有 `.env` 时从 [模板](../.env.example) 复制。先填写未注释的 13 项。主库可用完整 JDBC URL 替代主机、端口、库名和 schema。准备可写的绝对存储路径，确认历史共享挂载已就绪。切换旧库前先核对 [数据库接续](database.md) 和 [解析发布迁移](adr/0007-atomic-parse-publish-and-cache.md)。
2. 新部署生成独立的 `PAPERFLOW_SETTINGS_SECRET`，例如 `python3 -c 'import secrets; print(secrets.token_hex(32))'`。单独保管，恢复时与数据库配套。旧部署未显式设置时程序会从数据库密码和初始管理员密码等派生密钥，先安排迁移再改这些值。密钥不匹配会使旧 API Key 读取为空。
3. 首次建号填写 `PAPERFLOW_ADMIN_USERNAME` 和 `PAPERFLOW_ADMIN_PASSWORD`，确认独立主密钥和管理员账号生效后移除初始化凭据。启用解析还要登记 `PAPERFLOW_MINERU_DEPLOYMENT_VERSION`，此条件不在 13 项之内。
4. 从仓库根执行下列检查，再按 [README](../README.md) 启动。登录后先看「系统状态」和「服务配置」底部保存时间。仅启用需要的服务，首次保存前核对五组值。

```bash
python3 scripts/check_env.py --repo-only
python3 scripts/check_env.py --check-paths
docker compose config --quiet
```

第一条核对模板、扫描到的变量名、页面清单和配置字典。第二条还检查本机配置及当前用户对存储根的权限，缺少本机文件时仅警告。第三条检查 Compose 解析。它们都无法验证服务进程实际使用的数据库、页面缓存或解析指纹。

## 切换 MinerU

1. 暂停提交，排空排队和运行中的解析，记录原地址、档位、部署版本、实例 ID、批量及在途数。先留一份基线结果。若显存不足，排空后再停旧服务。
2. 选择下表一行。多进程从一个 Worker 开始。调整补丁前按 [MinerU 指南](../scripts/mineru/README.md) 生成指纹、对比相同 PDF。核验部署版本后再开放提交。

| 目标 | 启动与健康检查 | 后端和页面目标地址（默认端口） |
| --- | --- | --- |
| 单进程 | `./scripts/services/mineru.sh start`，再执行 `./scripts/services/mineru.sh health` | `http://127.0.0.1:18002` |
| 多进程 | `docker compose up -d --wait --wait-timeout 660 mineru-multiprocess`，检查 `/v1/health` | `http://127.0.0.1:18005` |

3. 在根 `.env` 设置 `PAPERFLOW_MINERU_URL`、已核验的 `PAPERFLOW_MINERU_DEPLOYMENT_VERSION` 和对应的 `PAPERFLOW_MINERU_INSTANCE_ID`，重启后端。若已保存过服务配置，同步修改页面地址并保存。部署版本随镜像、权重、默认档位或补丁变化，实例 ID 区分同地址下不同实例。
4. 测连接，再用一篇未命中缓存的小样验证解析即发布。**页面地址必须与后端启动地址一致**。即使探针正常，地址不匹配或版本缺失也会触发 [PARSER_VERSION_UNKNOWN](../backend/src/main/java/com/paperflow/adapters/files/MineruDeployment.java)。
5. 回退时排空后恢复旧服务、启动参数和页面地址，再验一篇。只回退批处理时将 `PAPERFLOW_MINERU_BATCH_SIZE` 和 `PAPERFLOW_MINERU_IN_FLIGHT` 都设为 1，重启后端即可。

## 配置因果抽取

- **启用**。启动 `docker compose up -d --wait --build causal-engine`。在页面填写 Java 可访问的引擎地址、对话模型和因果嵌入模型。容器内的 `127.0.0.1` 指容器自身，宿主模型需使用容器可达的地址并核对监听范围。分别测试连接，再选择入库模式、预算并启用。以一篇已关联 OpenAlex 且已发布全文的论文验证抽取、用量和产物下载。
- **更换引擎**。暂停提交并排空旧任务，保留[工作目录](local-storage.md)。修改宿主端口时同步检查已保存的引擎 URL。Worker 模式退回 `subprocess` 后重新执行 Compose up。关闭 SSE 用 `PAPERFLOW_CAUSAL_SSE_ENABLED=false` 并重启 Java。关闭抽取仍可查图谱。
- **独立事实库与增量刷新**。按[事实库规则](configuration-reference.md#因果)核实连接。需要增量刷新时由因果 schema 所有者确认目标库和 search_path 后执行 [V2 迁移](../backend/src/main/resources/db/causal/V2__causal_projection_change.sql)。主库 Flyway 不负责该脚本。缺表、修订缺口等情形回退全量刷新，详见 [ADR 0002](adr/0002-causal-fact-write-boundary.md)。

## 配置全文向量化

- 启动适配的嵌入服务。本机使用 `./scripts/services/qwen3-embed.sh start --gpu 0 --bg` 前先确认显存，再运行 `./scripts/services/qwen3-embed.sh test`。
- 根 `.env` 填写 [Milvus 地址、凭据与集合](configuration-reference.md#向量化)，重启 Java。页面「全文向量化」填写模型和地址，维度固定 2048，分别测试嵌入和 Milvus，启用后小批写入并试搜。因果嵌入另行配置。
- 更换模型、分块策略或集合前先规划重建与旧索引回退。只调传输时逐项测试 `PAPERFLOW_VECTOR_EMBEDDING_ENCODING=base64` 和 `PAPERFLOW_VECTOR_MILVUS_TRANSPORT=grpc`，回退为 `float` 和 `rest` 并重启 Java。对账压力大先降低 `PAPERFLOW_VECTOR_SYNC_BATCH_SIZE`。

## 改了没有生效

1. **查管理台**。在「配置总览」查具体项的来源和被覆盖的启动值。有权限可查 `GET /api/service-settings` 的脱敏结果。先核对当前实例，勿导出完整数据库 JSON。查看「系统状态」只能检查依赖，不能替代一次真实业务验证。
2. **查 Java 启动位置**。[application.yml](../backend/src/main/resources/application.yml) 把工作目录 `.env` 和上一级 `../.env` 按 properties 导入，同名项后导入优先。常见同名来源依次是命令行、JVM 系统属性、进程环境、导入文件、程序默认值。页面覆盖发生在 Java 构造启动默认值之后。[Spring Boot 外部配置](https://docs.spring.io/spring-boot/3.3/reference/features/external-config.html)
3. **查容器**。Shell 变量优先于 Compose 插值文件，只有 [compose.yaml](../compose.yaml) 引用并传入的内容才会进入容器。改动后对目标服务执行 `docker compose up -d --wait 服务名`。注意含美元符号的值可能触发插值告警，勿把完整配置或凭据贴进日志。[Compose 插值规则](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/)
4. **查 Vite**。`npm --prefix frontend` 下 [Vite 配置](../frontend/vite.config.ts) 从前端工作目录加载。用 `PAPERFLOW_API_TARGET=http://127.0.0.1:8096 npm --prefix frontend run dev` 或写入 `frontend/.env.local`。生产另改反向代理，SSE 需关闭代理缓冲。
5. **缓存报损**。遇到 `PARSE_CACHE_CORRUPT`，定位源 parse_id，从同一时点备份恢复 `parsed/<parse_id>/` 整个目录和 `v2_content_block`，按清单摘要复核后重试。不要删除缓存记录来绕过问题。

## 日常命令与维护

[服务启停与探针](../scripts/services/README.md) · [因果引擎](../causal-engine/README.md) · [前后端构建与测试](../README.md#验证) · [管理端契约](openapi.yaml) · [客户端契约](openapi-client.yaml)

```bash
mvn -f backend/pom.xml -DskipTests package
java -jar backend/target/paperflow-v2-0.1.0-SNAPSHOT.jar
# 另开终端，按部署端口调整
curl --fail http://127.0.0.1:8095/api/csrf
npm --prefix frontend ci
npm --prefix frontend run build
```

前端生产目录为 `frontend/dist/`。配置维护与引擎回归可用以下命令。数据库端到端测试仅使用独立测试库，见 README。

```bash
python3 -m unittest scripts.test_check_env
python3 -m unittest discover -s scripts/mineru/tests -p 'test_*.py'
docker run --rm -v "$(pwd)/causal-engine:/app" -w /app paperflow-v2-causal-engine \
  python3 -m unittest discover -s tests -p 'test_*.py'
```

## 后续治理建议

以下为建议，尚未实现。每个变量保留一个日常修改入口。跨组件绑定的 MinerU 地址应由部署登记，页面选择已核验实例。可继续增加实例版本和变更预览，再支持按字段恢复继承、版本回退和多实例刷新。当前已有的数据库和审计可以继续利用。

部署差异外置可参考 [Twelve-Factor Config](https://12factor.net/config)。优先把 Java 与 Compose 的密钥注入分开，若使用 [Compose Secrets](https://docs.docker.com/compose/how-tos/use-secrets/)，需让应用支持从挂载文件读取。对高风险配置借鉴 [AWS AppConfig](https://docs.aws.amazon.com/appconfig/latest/userguide/what-is-appconfig.html) 的校验、分阶段发布与异常回退。等跨实例同步和分批发布成为经常性需求时再评估独立配置中心。
