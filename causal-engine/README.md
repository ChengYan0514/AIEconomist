# Causal Engine Sidecar

运行 `ClaimInEconomics` 因果抽取算法的无数据库 HTTP Sidecar 服务，供 AI Economist Java 后端通过 `PAPERFLOW_CAUSAL_ENGINE_URL` 对接。

## 本地启动

```bash
python3 -m venv causal-engine/.venv
causal-engine/.venv/bin/pip install -r causal-engine/requirements.txt
CAUSAL_CHAT_API_KEY=... CAUSAL_EMBEDDING_API_KEY=... \
  causal-engine/.venv/bin/uvicorn app:app --app-dir causal-engine --host 127.0.0.1 --port 18003
```

## Docker Compose 启动（默认随基础服务启动）

模型参数与 API Key 可在平台管理台「系统管理 → 服务配置」中动态配置，容器启动时无需预先写入密钥：

```bash
docker compose up -d --build causal-engine
curl --fail http://127.0.0.1:18003/v1/health
```

## 执行方式与回退

默认启动两个常驻工作进程，由 `CAUSAL_ENGINE_MAX_WORKERS` 控制。每个进程一次处理一篇论文，单篇运行时限由 `CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS` 控制，默认 3600 秒。设置 `CAUSAL_ENGINE_WORKER_MODE=subprocess` 可为每篇论文单独启动进程。设置 Java 的 `PAPERFLOW_CAUSAL_SSE_ENABLED=false` 可切换到状态轮询。

运行目录按 `CAUSAL_ENGINE_RETENTION_HOURS` 保留，默认 168 小时。提交时触发过期检查，连续两轮扫描至少间隔 5 分钟。清理跳过仍在执行和正在复制检查点的运行。

切换镜像前，暂停提交并让当前版本的任务完成。为引擎保留工作目录，可继续读取终态和产物。新版本只复用指纹匹配的阶段检查点。同一任务恢复时，已预占的外呼计入累计预算。预热调用也计入总量，`map.warmup_max_calls` 另行限制预热次数。嵌入服务在相同端点和模型名下升级时，可在引擎 YAML 中更新 `models.embedding.service_version` 来重建 STW 矩阵。

[ADR 0003](../docs/adr/0003-causal-engine-http-sidecar.md) 定义状态查询、SSE 重放及回退契约。
