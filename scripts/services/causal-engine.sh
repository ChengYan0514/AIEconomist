#!/usr/bin/env bash
set -euo pipefail

# Causal Engine Sidecar Docker 服务管理脚本
# 复用仓库根目录 compose.yaml 中的 causal-engine 服务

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

PORT="${PAPERFLOW_CAUSAL_ENGINE_PORT:-$(read_env_var PAPERFLOW_CAUSAL_ENGINE_PORT 18003)}"
BUILD_IMAGE="false"
WAIT_READY="true"
WAIT_TIMEOUT="120"
FOLLOW_LOGS="false"
LOG_LINES="100"

usage() {
  cat <<EOF
用法:
  $(basename "$0") start [--build] [--no-wait]   启动 Causal Engine 容器
  $(basename "$0") rebuild [--no-wait]           重新构建镜像并启动 Causal Engine 容器
  $(basename "$0") stop                          停止 Causal Engine 容器（不影响 MinerU）
  $(basename "$0") rm                            停止并移除 Causal Engine 容器
  $(basename "$0") restart                       重启 Causal Engine 容器
  $(basename "$0") status                        查看容器状态与健康检查
  $(basename "$0") logs [-f] [-n LINES]          查看容器日志
  $(basename "$0") health [--port <PORT>]        检查 /v1/health 接口

说明:
  • 默认从 .env 读取 PAPERFLOW_CAUSAL_ENGINE_PORT（当前默认 ${PORT}）。
  • 模型地址与 API Key 由管理台「系统管理 → 服务配置」动态下发，启动容器无需在 .env 预填密钥。
EOF
}

compose_cmd() {
  PAPERFLOW_CAUSAL_ENGINE_PORT="$PORT" \
    docker compose -f "$COMPOSE_FILE" "$@"
}

cmd_health() {
  local url="http://127.0.0.1:${PORT}/v1/health"
  if curl --fail --silent --show-error --max-time 5 "$url"; then
    echo ""
    echo "Causal Engine 健康检查通过：${url}"
  else
    echo ""
    echo "Causal Engine 不可用：${url}" >&2
    return 1
  fi
}

cmd_start() {
  local args=(up -d)
  if [[ "$BUILD_IMAGE" == "true" ]]; then
    args+=(--build)
  fi
  if [[ "$WAIT_READY" == "true" ]]; then
    args+=(--wait --wait-timeout "$WAIT_TIMEOUT")
  fi
  args+=(causal-engine)

  echo "准备启动 Causal Engine Docker 服务（http://127.0.0.1:${PORT}）..."
  compose_cmd "${args[@]}"
  if [[ "$WAIT_READY" == "true" ]]; then
    cmd_health
  fi
}

cmd_stop() {
  echo "正在停止 Causal Engine 容器..."
  compose_cmd stop causal-engine
  echo "Causal Engine 已停止。"
}

cmd_rm() {
  echo "正在停止并移除 Causal Engine 容器..."
  compose_cmd rm -sf causal-engine
  echo "Causal Engine 已停止并移除。"
}

cmd_restart() {
  echo "正在重启 Causal Engine 容器..."
  compose_cmd restart causal-engine
  cmd_health || true
}

cmd_status() {
  compose_cmd ps -a causal-engine
  echo ""
  cmd_health || true
}

cmd_logs() {
  if [[ "$FOLLOW_LOGS" == "true" ]]; then
    exec env PAPERFLOW_CAUSAL_ENGINE_PORT="$PORT" \
      docker compose -f "$COMPOSE_FILE" logs --tail "$LOG_LINES" -f causal-engine
  else
    compose_cmd logs --tail "$LOG_LINES" causal-engine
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
    --build)
      BUILD_IMAGE="true"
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
  rebuild) BUILD_IMAGE="true"; cmd_start ;;
  stop)    cmd_stop ;;
  rm)      cmd_rm ;;
  restart) cmd_restart ;;
  status)  cmd_status ;;
  logs)    cmd_logs ;;
  health)  cmd_health ;;
  *)
    echo "未知命令：${ACTION}" >&2
    usage
    exit 1
    ;;
esac
