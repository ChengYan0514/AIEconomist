# MinerU 多进程与批处理

现有 `mineru` 服务继续运行单进程 V1 API。多进程服务使用 `nsfc-mineru-production:4.1.3-v2`，依次启动独立 vLLM、预载模型的 API Worker 和 Router。宿主机默认只监听 `127.0.0.1:18005`。

```bash
docker compose up -d --wait --wait-timeout 660 mineru-multiprocess
docker compose logs -f mineru-multiprocess
docker compose stop mineru-multiprocess
```

调高 `PAPERFLOW_MINERU_STARTUP_SECONDS` 时同步延长 Compose 的 `--wait-timeout`。先用 1 个 Worker、每 Worker 并发 1 和单篇提交做对照，逐次变更一个参数。Worker 数量上限为 12，每 Worker 并发上限为 2。检查显存、CPU、暂存盘、写库等待和错误率后再扩容。Worker、VLM 和 Router 使用各自的暂存目录。Router 的健康检查验证已登记的远程 Worker 数量、Worker 解析能力和模型发现。可在 `PAPERFLOW_MINERU_SAMPLE_DIR` 放一篇 PDF，并设置 `PAPERFLOW_MINERU_SAMPLE_PDF=/samples/<file>.pdf`，使部署就绪前通过 Router 完成一次实际上传、解析和下载。

排空单进程任务后，将后端 `PAPERFLOW_MINERU_URL` 指向 `http://127.0.0.1:18005`，登记已核验的 `PAPERFLOW_MINERU_DEPLOYMENT_VERSION` 和稳定的 `PAPERFLOW_MINERU_INSTANCE_ID`。若系统管理中保存过 MinerU 地址，需同步更新。不同实例使用不同标识，即使复用原地址，同一实例重启沿用原标识。部署版本随实际镜像、模型权重、默认档位或补丁配置调整。

`PAPERFLOW_MINERU_BATCH_SIZE` 控制每个远端任务的文件数，`PAPERFLOW_MINERU_IN_FLIGHT` 控制单个后端的解析窗口，默认均为 1。每批最多 16 篇且不超过在途上限，单个后端在途最多 24 篇。连接、状态查询与文件传输分别使用 `PAPERFLOW_MINERU_CONNECT_TIMEOUT`、`PAPERFLOW_MINERU_POLL_TIMEOUT` 和 `PAPERFLOW_MINERU_TRANSFER_TIMEOUT`。整篇解析仍使用服务配置中的总超时，默认由 `PAPERFLOW_MINERU_TIMEOUT` 提供。

回退前停止新提交，等待在途下载或记录未完成的任务及原服务地址。保留原服务供已提交任务收尾。将批大小和在途上限恢复为 1 可独立回退批处理。回退部署时切到单进程服务并恢复对应的版本和实例标识。远端提交结果未知时先对账，再按处理任务原有规则重试。

## 补丁与质量对照

补丁默认关闭。五个开关可以独立启用。压缩 JSON 保留数据结构，ZIP_STORED 改变归档压缩方式，输出白名单从默认包省略 `middle_json.json` 并保留结构化内容、Markdown 和图片。OpenCV 只替换显式尺寸的线性缩放。布局批量参数为 0 时沿用镜像默认参数，1–8 覆盖布局推理批量大小。

使用与 Compose 一致的选项生成指纹。以下示例只打开 ZIP_STORED。

```bash
MINERU_PATCH_ZIP_STORED=1 python3 -m scripts.mineru.patches
```

对应设置 `PAPERFLOW_MINERU_PATCH_ZIP_STORED=1` 和 `PAPERFLOW_MINERU_PATCH_FINGERPRINT`，并在后端的解析部署版本中纳入核验过的补丁指纹。启动模块保留镜像 Python 初始化，Worker 从只读挂载加载补丁，核验镜像源码摘要及函数来源。配置指纹或目标源码不匹配时，Supervisor 会停止部署。

用数字版、扫描版、多栏、中英文、公式、图表和低清 PDF 逐篇对照。重复运行基线，记录自身波动和差异，再验证全文阅读页提供的内容与资源完整性。

```bash
python3 -m scripts.mineru.sample http://127.0.0.1:18002 paper.pdf baseline.zip
python3 -m scripts.mineru.sample http://127.0.0.1:18002 paper.pdf baseline-repeat.zip
python3 -m scripts.mineru.sample http://127.0.0.1:18005 paper.pdf candidate.zip
python3 -m scripts.mineru.quality_diff baseline.zip baseline-repeat.zip
python3 -m scripts.mineru.quality_diff baseline.zip candidate.zip
python3 -m unittest discover -s scripts/mineru/tests
```

对照工具核对页码、阅读顺序、结构化块、正文、表格、图片字节及块引用。有差异时返回非零退出码。新增缺页、错配、资源缺失或无法解释的识别退化时停用对应补丁。
