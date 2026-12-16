#!/usr/bin/env bash
set -euo pipefail

# MinerU PDF 解析 Docker 服务手动管理脚本（不自启动，随用随开随停）
# 复用仓库根目录 compose.yaml 中的 mineru 服务（profiles: ["mineru"], restart: "no"）

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
COMPOSE_FILE="${REPO_ROOT}/compose.yaml"
ENV_FILE="${REPO_ROOT}/.env"

read_env_var() {
  local key="$1"
  local default_val="$2"
  if [[ -f "$ENV_FILE" ]]; then
    local val
    val="$(awk -F= -v k="$key" '$0 ~ "^" k "=" {sub("^[^=]*=", ""); print; exit}' "$ENV_FILE" | tr -d '\r')"
    if [[ -n "$val" ]]; then
      val="${val%\"}"
      val="${val#\"}"
      val="${val%\'}"
      val="${val#\'}"
      echo "$val"
      return 0
    fi
  fi
  echo "$default_val"
}

GPU_ID="${PAPERFLOW_MINERU_GPU:-$(read_env_var PAPERFLOW_MINERU_GPU 0)}"
PORT="${PAPERFLOW_MINERU_PORT:-$(read_env_var PAPERFLOW_MINERU_PORT 18002)}"
WAIT_READY="true"
WAIT_TIMEOUT="600"
INTERACTIVE_GPU="false"
FOLLOW_LOGS="false"
LOG_LINES="100"

usage() {
  cat <<EOF
用法:
  $(basename "$0") start [--gpu <ID> | -i] [--port <PORT>] [--no-wait]   启动 MinerU 容器
  $(basename "$0") stop                                                  停止并移除 MinerU 容器（释放显存，不影响其他容器）
  $(basename "$0") restart [--gpu <ID> | -i] [--port <PORT>] [--no-wait] 重启 MinerU 容器
  $(basename "$0") status                                                查看容器状态与健康检查
  $(basename "$0") logs [-f] [-n LINES]                                  查看容器日志
  $(basename "$0") health [--port <PORT>]                                检查 /v1/health 接口
  $(basename "$0") gpus                                                  查看宿主机 GPU 显存与利用率

说明:
  • compose.yaml 已为 mineru 配置 profiles: ["mineru"] 与 restart: "no"，不会随宿主机/Docker 重启或 docker compose up 自动启动。
  • 默认从 .env 读取 PAPERFLOW_MINERU_GPU（当前默认 ${GPU_ID}）与 PAPERFLOW_MINERU_PORT（当前默认 ${PORT}）。

示例:
  $(basename "$0") start                 按 .env 配置启动并等待就绪
  $(basename "$0") start --gpu 1         临时指定 GPU 1 启动
  $(basename "$0") start -i              交互式查看显存并选择 GPU 启动
  $(basename "$0") stop                  用完立即停止并释放显存
EOF
}

show_gpus() {
  echo "当前宿主机 GPU 状态："
  echo "-------------------------------------------------------------------"
  nvidia-smi --query-gpu=index,name,memory.used,memory.free,memory.total,utilization.gpu \
    --format=csv,noheader | awk -F', ' '{printf "  GPU %-2s | %-24s | 已用 %-10s | 空闲 %-10s | 总计 %-10s | 利用率 %s\n", $1, $2, $3, $4, $5, $6}'
  echo "-------------------------------------------------------------------"
}

compose_cmd() {
  PAPERFLOW_MINERU_GPU="$GPU_ID" PAPERFLOW_MINERU_PORT="$PORT" \
    docker compose -f "$COMPOSE_FILE" --profile mineru "$@"
}

cmd_health() {
  local url="http://127.0.0.1:${PORT}/v1/health"
  if curl --fail --silent --show-error --max-time 5 "$url"; then
    echo ""
    echo "MinerU 健康检查通过：${url}"
  else
    echo ""
    echo "MinerU 不可用：${url}" >&2
    return 1
  fi
}

cmd_start() {
  if [[ "$INTERACTIVE_GPU" == "true" ]]; then
    show_gpus
    read -r -p "请输入 MinerU 要使用的 GPU 编号（默认 ${GPU_ID}）: " picked
    if [[ -n "$picked" ]]; then
      GPU_ID="$picked"
    fi
  fi

  if [[ ! "$GPU_ID" =~ ^[0-9]+$ ]]; then
    echo "错误：GPU 编号必须是单个数字，收到：'${GPU_ID}'" >&2
    exit 1
  fi

  echo "准备启动 MinerU Docker 服务（不自启动模式）："
  echo "  GPU:       ${GPU_ID}"
  echo "  监听地址:  http://127.0.0.1:${PORT}"
  echo "  Compose:   ${COMPOSE_FILE}"

  if [[ "$WAIT_READY" == "true" ]]; then
    compose_cmd up -d --wait --wait-timeout "$WAIT_TIMEOUT" mineru
    cmd_health
  else
    compose_cmd up -d mineru
    echo "容器已创建，可通过 '$(basename "$0") logs -f' 查看启动进度。"
  fi
}

cmd_stop() {
  echo "正在停止并移除 MinerU 容器（不影响 causal-engine）..."
  compose_cmd rm -sf mineru
  echo "MinerU 已停止并清理，显存已释放。"
}

cmd_status() {
  compose_cmd ps -a mineru
  echo ""
  cmd_health || true
}

cmd_logs() {
  if [[ "$FOLLOW_LOGS" == "true" ]]; then
    exec env PAPERFLOW_MINERU_GPU="$GPU_ID" PAPERFLOW_MINERU_PORT="$PORT" \
      docker compose -f "$COMPOSE_FILE" --profile mineru logs --tail "$LOG_LINES" -f mineru
  else
    compose_cmd logs --tail "$LOG_LINES" mineru
  fi
}

ACTION="${1:-}"
if [[ -z "$ACTION" || "$ACTION" == "-h" || "$ACTION" == "--help" ]]; then
  usage
  exit 0
fi
shift

while [[ $# -gt 0 ]]; do
  case "$1" in
    --gpu|-g)
      GPU_ID="$2"
      shift 2
      ;;
    -i|--interactive)
      INTERACTIVE_GPU="true"
      shift
      ;;
    --port|-p)
      PORT="$2"
      shift 2
      ;;
    --no-wait)
      WAIT_READY="false"
      shift
      ;;
    --wait-timeout)
      WAIT_TIMEOUT="$2"
      shift 2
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
      echo "未知参数：$1" >&2
      usage
      exit 1
      ;;
  esac
done

case "$ACTION" in
  start)   cmd_start ;;
  stop)    cmd_stop ;;
  restart) cmd_stop; cmd_start ;;
  status)  cmd_status ;;
  logs)    cmd_logs ;;
  health)  cmd_health ;;
  gpus)    show_gpus ;;
  *)
    echo "未知命令：${ACTION}" >&2
    usage
    exit 1
    ;;
esac
