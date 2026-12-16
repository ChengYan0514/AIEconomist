#!/usr/bin/env bash
set -euo pipefail

# Qwen3-Embedding-8B 本地 vLLM 管理脚本（复制并适配自 /root/servers/embeddings/start_qwen3_embed.sh）
# 配套 Paperflow v2 全文向量化服务，输出模型名：qwen3-embed-8b，支持 MRL 2048 维输出

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
RUNTIME_DIR="${REPO_ROOT}/var/services"

MODEL_DIR="${MODEL_DIR:-/root/servers/embeddings/Qwen3-Embedding-8B}"
VLLM_BIN="${VLLM_BIN:-/usr/local/lib/miniconda3/bin/vllm}"
SERVED_MODEL_NAME="${SERVED_MODEL_NAME:-qwen3-embed-8b}"
HOST="${HOST:-127.0.0.1}"
PORT="${PORT:-18004}"
GPU_MEM="${GPU_MEM:-0.35}"
MAX_MODEL_LEN="${MAX_MODEL_LEN:-8192}"

PID_FILE="${PID_FILE:-${RUNTIME_DIR}/qwen3-embed-8b.pid}"
LOG_FILE="${LOG_FILE:-${RUNTIME_DIR}/qwen3-embed-8b.log}"
LEGACY_PID_FILE="/root/servers/embeddings/qwen3-embed-8b.pid"
LEGACY_LOG_FILE="/root/servers/embeddings/qwen3-embed-8b.log"

usage() {
  cat <<EOF
用法:
  $(basename "$0") [start] [--gpu <ID>] [--port <PORT>] [--host <HOST>] [--mem <0.1-0.95>] [--max-len <N>] [--bg]
  $(basename "$0") status                 查看运行状态
  $(basename "$0") stop                   停止后台服务
  $(basename "$0") logs [-f] [-n LINES]   查看运行日志
  $(basename "$0") test [--port P]        测试 /v1/embeddings 接口（校验 2048 维与 L2 归一化）
  $(basename "$0") gpus                   查看宿主机 GPU 显存与利用率

示例:
  $(basename "$0")                        交互式查看显存并手动输入 GPU 编号（前台启动）
  $(basename "$0") --gpu 1 --bg           在 GPU 1 后台启动（默认 127.0.0.1:18004）
  $(basename "$0") --gpu 4 --port 18004 --bg
  $(basename "$0") status
  $(basename "$0") test
  $(basename "$0") stop
EOF
}

show_gpus() {
  echo "当前宿主机 GPU 状态："
  echo "-------------------------------------------------------------------"
  nvidia-smi --query-gpu=index,name,memory.used,memory.free,memory.total,utilization.gpu \
    --format=csv,noheader | awk -F', ' '{printf "  GPU %-2s | %-24s | 已用 %-10s | 空闲 %-10s | 总计 %-10s | 利用率 %s\n", $1, $2, $3, $4, $5, $6}'
  echo "-------------------------------------------------------------------"
}

find_active_pid_file() {
  if [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "$PID_FILE"
    return 0
  fi
  if [[ -f "$LEGACY_PID_FILE" ]] && kill -0 "$(cat "$LEGACY_PID_FILE")" 2>/dev/null; then
    echo "$LEGACY_PID_FILE"
    return 0
  fi
  return 1
}

resolve_log_file() {
  local active_pid_file=""
  if active_pid_file="$(find_active_pid_file)"; then
    if [[ "$active_pid_file" == "$LEGACY_PID_FILE" && -f "$LEGACY_LOG_FILE" ]]; then
      echo "$LEGACY_LOG_FILE"
      return 0
    fi
  fi
  if [[ -f "$LOG_FILE" ]]; then
    echo "$LOG_FILE"
  elif [[ -f "$LEGACY_LOG_FILE" ]]; then
    echo "$LEGACY_LOG_FILE"
  else
    echo "$LOG_FILE"
  fi
}

cmd_status() {
  local active_pid_file=""
  if active_pid_file="$(find_active_pid_file)"; then
    local pid log_path
    pid="$(cat "$active_pid_file")"
    log_path="$(resolve_log_file)"
    echo "状态：运行中 (PID=${pid})"
    echo "PID文件：${active_pid_file}"
    echo "日志：${log_path}"
    echo "地址：http://${HOST}:${PORT}/v1/embeddings"
  else
    echo "状态：未在后台运行（若为前台启动请检查对应终端）"
    [[ -f "$PID_FILE" ]] && rm -f "$PID_FILE"
  fi
}

cmd_stop() {
  local active_pid_file=""
  if active_pid_file="$(find_active_pid_file)"; then
    local pid
    pid="$(cat "$active_pid_file")"
    echo "正在停止 qwen3-embed-8b (PID=${pid}, PID文件=${active_pid_file})..."
    kill "$pid"
    for _ in $(seq 1 20); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.5
    done
    if kill -0 "$pid" 2>/dev/null; then
      echo "进程未及时退出，执行强制结束..."
      kill -9 "$pid" || true
    fi
    rm -f "$active_pid_file"
    echo "已停止。"
  else
    [[ -f "$PID_FILE" ]] && rm -f "$PID_FILE"
    echo "未检测到后台运行中的 qwen3-embed-8b 进程。"
  fi
}

cmd_logs() {
  local log_path
  log_path="$(resolve_log_file)"
  if [[ ! -f "$log_path" ]]; then
    echo "日志文件不存在：${log_path}" >&2
    exit 1
  fi
  if [[ "$FOLLOW_LOGS" == "true" ]]; then
    exec tail -n "$LOG_LINES" -f "$log_path"
  else
    tail -n "$LOG_LINES" "$log_path"
  fi
}

cmd_test() {
  echo "正在测试 http://${HOST}:${PORT}/v1/embeddings (model=${SERVED_MODEL_NAME}, dimensions=2048)..."
  python3 - "$HOST" "$PORT" "$SERVED_MODEL_NAME" <<'PY'
import json, math, sys, urllib.request

host, port, model = sys.argv[1], sys.argv[2], sys.argv[3]
url = f"http://{host}:{port}/v1/embeddings"
payload = {
    "model": model,
    "input": ["Local governments in the United States spend billions on firm relocation incentives."],
    "dimensions": 2048,
}
req = urllib.request.Request(
    url,
    data=json.dumps(payload).encode("utf-8"),
    headers={"Content-Type": "application/json"},
    method="POST",
)
with urllib.request.urlopen(req, timeout=30) as resp:
    data = json.loads(resp.read().decode("utf-8"))

vec = data["data"][0]["embedding"]
norm = math.sqrt(sum(x * x for x in vec))
print(f"OK! model={data.get('model')} | dim={len(vec)} | l2_norm={norm:.6f} | head={vec[:3]}")
assert len(vec) == 2048, f"期望 2048 维，实际返回 {len(vec)} 维"
assert abs(norm - 1.0) < 1e-3, f"向量未完成 L2 归一化，norm={norm}"
print("校验通过：维度为 2048 且已完成 L2 归一化，可直接对接 Milvus sit_chunks_v3。")
PY
}

ACTION="start"
GPU_ID=""
BACKGROUND="false"
FOLLOW_LOGS="false"
LOG_LINES="100"

if [[ $# -gt 0 ]]; then
  case "$1" in
    start|stop|status|logs|test|gpus)
      ACTION="$1"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
  esac
fi

while [[ $# -gt 0 ]]; do
  case "$1" in
    --gpu|-g)
      GPU_ID="$2"
      shift 2
      ;;
    --port|-p)
      PORT="$2"
      shift 2
      ;;
    --host)
      HOST="$2"
      shift 2
      ;;
    --mem)
      GPU_MEM="$2"
      shift 2
      ;;
    --max-len)
      MAX_MODEL_LEN="$2"
      shift 2
      ;;
    --bg|-d)
      BACKGROUND="true"
      shift
      ;;
    -f|--follow)
      FOLLOW_LOGS="true"
      shift
      ;;
    -n|--tail)
      LOG_LINES="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      if [[ "$ACTION" == "start" && -z "$GPU_ID" && "$1" =~ ^[0-9]+(,[0-9]+)*$ ]]; then
        GPU_ID="$1"
        shift
      else
        echo "未知参数：$1" >&2
        usage
        exit 1
      fi
      ;;
  esac
done

case "$ACTION" in
  status) cmd_status; exit 0 ;;
  stop)   cmd_stop; exit 0 ;;
  logs)   cmd_logs; exit 0 ;;
  test)   cmd_test; exit 0 ;;
  gpus)   show_gpus; exit 0 ;;
esac

if [[ ! -x "$VLLM_BIN" ]]; then
  echo "错误：未找到可执行文件 $VLLM_BIN" >&2
  exit 1
fi
if [[ ! -d "$MODEL_DIR" ]]; then
  echo "错误：模型目录不存在 $MODEL_DIR" >&2
  exit 1
fi

if active_pid_file="$(find_active_pid_file)"; then
  echo "检测到服务已在运行 (PID=$(cat "$active_pid_file"))，请先执行: $(basename "$0") stop" >&2
  exit 1
fi

if [[ -z "$GPU_ID" ]]; then
  show_gpus
  read -r -p "请输入要使用的 GPU 编号（如 1 或 4，建议选择空闲显存 >= 24GB 的卡）: " GPU_ID
fi

if [[ ! "$GPU_ID" =~ ^[0-9]+$ ]]; then
  echo "错误：嵌入模型单卡运行即可，请输入单个数字 GPU 编号（如 1）。收到：'${GPU_ID}'" >&2
  exit 1
fi

CMD=(
  "$VLLM_BIN" serve "$MODEL_DIR"
  --served-model-name "$SERVED_MODEL_NAME"
  --runner pooling
  --convert embed
  --hf-overrides '{"is_matryoshka": true}'
  --dtype bfloat16
  --host "$HOST"
  --port "$PORT"
  --gpu-memory-utilization "$GPU_MEM"
  --max-model-len "$MAX_MODEL_LEN"
)

echo "准备启动嵌入模型服务："
echo "  GPU:       CUDA_VISIBLE_DEVICES=${GPU_ID}"
echo "  模型目录:  ${MODEL_DIR}"
echo "  服务名称:  ${SERVED_MODEL_NAME}"
echo "  监听地址:  http://${HOST}:${PORT}/v1/embeddings"
echo "  显存比例:  ${GPU_MEM} (A800 80GB 约占用 $(awk "BEGIN {printf \"%.0f\", 80*${GPU_MEM}}") GB)"
echo "  最大长度:  ${MAX_MODEL_LEN} tokens"

if [[ "$BACKGROUND" == "true" ]]; then
  mkdir -p "$(dirname "$PID_FILE")" "$(dirname "$LOG_FILE")"
  nohup env CUDA_VISIBLE_DEVICES="$GPU_ID" "${CMD[@]}" > "$LOG_FILE" 2>&1 &
  NEW_PID=$!
  echo "$NEW_PID" > "$PID_FILE"
  echo "已在后台启动 (PID=${NEW_PID})。"
  echo "查看启动日志：$(basename "$0") logs -f"
  echo "加载完成后校验：$(basename "$0") test --port ${PORT}"
else
  exec env CUDA_VISIBLE_DEVICES="$GPU_ID" "${CMD[@]}"
fi
