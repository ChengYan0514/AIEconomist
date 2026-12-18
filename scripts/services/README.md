# 本地依赖服务手动管理脚本

本目录收口 Paperflow v2 开发阶段所需的三个本机 AI / Sidecar 服务启停脚本，均从仓库根目录（或任意目录）直接执行。

| 服务 | 脚本 | 默认地址 | 运行方式 | 自启动策略 |
| --- | --- | --- | --- | --- |
| **嵌入模型** (`qwen3-embed-8b`) | `scripts/services/qwen3-embed.sh` | `http://127.0.0.1:18004/v1` | 宿主机 vLLM（单卡 GPU） | 手动启停 |
| **MinerU PDF 解析** (`mineru`) | `scripts/services/mineru.sh` | `http://127.0.0.1:18002` | Docker Compose（单卡 GPU） | **禁用自启动**（`profiles: ["mineru"]` + `restart: "no"`） |
| **因果抽取引擎** (`causal-engine`) | `scripts/services/causal-engine.sh` | `http://127.0.0.1:18003` | Docker Compose（CPU） | 容器内 `unless-stopped`（手动 `stop` 后不会自启） |

---

## 1. 嵌入模型服务 (`qwen3-embed.sh`)

基于宿主机 `/usr/local/lib/miniconda3/bin/vllm` 加载 `/root/servers/embeddings/Qwen3-Embedding-8B`（支持 2048 维 MRL 与 L2 归一化）。PID 与日志默认写入 `var/services/`（已加入 `.gitignore`），同时兼容检测从 `/root/servers/embeddings/` 启动的存量后台进程。

```bash
# 交互式查看 GPU 显存并选择卡号（前台启动）
./scripts/services/qwen3-embed.sh

# 指定 GPU 后台启动（默认 127.0.0.1:18004）
./scripts/services/qwen3-embed.sh start --gpu 0 --bg

# 查看状态 / 实时日志 / 校验 2048 维接口 / 停止
./scripts/services/qwen3-embed.sh status
./scripts/services/qwen3-embed.sh logs -f
./scripts/services/qwen3-embed.sh test
./scripts/services/qwen3-embed.sh stop
```

可通过环境变量覆盖：`MODEL_DIR`、`VLLM_BIN`、`SERVED_MODEL_NAME`、`HOST`、`PORT`、`GPU_MEM`、`MAX_MODEL_LEN`。

---

## 2. MinerU Docker 服务 (`mineru.sh`)

复用仓库根目录 `compose.yaml` 的 `mineru` 服务（镜像 `nsfc-mineru-production:4.1.3-v2`）。
已配置 `profiles: ["mineru"]` 与 `restart: "no"`，执行 `docker compose up -d` 或宿主机/Docker 重启均**不会自动拉起**，确保随用随开随停；`stop` 会停止并移除 `mineru` 容器释放显存，不影响 `causal-engine`。

```bash
# 查看宿主机 GPU 空闲显存
./scripts/services/mineru.sh gpus

# 按 .env 默认 GPU/端口启动并等待健康检查就绪
./scripts/services/mineru.sh start

# 临时指定 GPU 或交互式选卡启动（避免与嵌入模型抢同一张显存紧张的卡）
./scripts/services/mineru.sh start --gpu 1
./scripts/services/mineru.sh start -i

# 查看状态 / 日志 / 健康检查
./scripts/services/mineru.sh status
./scripts/services/mineru.sh logs -f
./scripts/services/mineru.sh health

# 用完立即停止并释放显存
./scripts/services/mineru.sh stop
```

---

多进程部署与解析批处理参见 [MinerU 多进程与批处理](../mineru/README.md)。

## 3. Causal Engine Docker 服务 (`causal-engine.sh`)

复用仓库根目录 `compose.yaml` 的 `causal-engine` 服务，模型凭据在管理台「系统管理 → 服务配置」动态下发。

```bash
# 启动 / 重新构建并启动
./scripts/services/causal-engine.sh start
./scripts/services/causal-engine.sh rebuild

# 查看状态 / 实时日志 / 健康检查
./scripts/services/causal-engine.sh status
./scripts/services/causal-engine.sh logs -f
./scripts/services/causal-engine.sh health

# 停止 / 重启 / 停止并移除容器（均不影响 MinerU）
./scripts/services/causal-engine.sh stop
./scripts/services/causal-engine.sh restart
./scripts/services/causal-engine.sh rm
```
