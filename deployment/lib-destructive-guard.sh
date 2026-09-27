#!/usr/bin/env bash
# =============================================================================
# deployment/lib-destructive-guard.sh —— 清库/破坏性操作的环境硬门禁
#                                     （ADR-0084 决策 4；spec 041 / T20；SC-012）
#
# 规范原文（ADR-0084 决策 4）：
#   「清库工具**必须**显式要求 `APP_ENV=development` 或 `APP_ENV=test`；
#     任一其他值、缺失值或目标库无法识别 ⇒ **失败且零删除**（fail-closed）。」
#
# 本库把这句话机器化。受它约束的破坏性入口（全仓三处，均已接入）：
#   - demo/reset.sh                    重放 schema + TRUNCATE 8 个业务库
#   - demo/truncate-transactional.py   TRUNCATE 各库事务表
#   - schema-replay.sh                 DROP 目标实例全部用户库后重建
#
# 用法（source 后调用；命中即 exit 1，且**不做任何删除**）：
#   source "$(dirname "$0")/lib-destructive-guard.sh"
#   guard_destructive_operation "reset.sh"
#   guard_destructive_operation "schema-replay.sh" "$HOST_ARG"   # 需校验连接目标主机时传入
#
# 判定（任一不满足即拒绝）：
#   ① APP_ENV 必须**显式**为 development 或 test —— 缺失或为其他值一律拒绝；
#   ② 目标 MySQL 主机（若给出）必须是本地回环 localhost / 127.0.0.1 / ::1。
#
# ⚠️ 这是 fail-closed：默认**拒绝**。跑演示/复位前请显式声明环境，例如
#      APP_ENV=development bash deployment/demo/reset.sh
#   CI 由 workflow 的 job env 统一注入 APP_ENV=test（.github/workflows/{schema,e2e}.yml）。
# =============================================================================

ALLOWED_APP_ENVS="development test"

is_local_host() {
  case "${1:-}" in
    ''|localhost|127.0.0.1|::1) return 0 ;;
    *) return 1 ;;
  esac
}

guard_destructive_operation() {
  local script="${1:?guard_destructive_operation <script-name> [<mysql-host>]}"
  local host="${2:-}"

  local env="${APP_ENV:-}"
  if [ -z "$env" ]; then
    echo "[guard] 拒绝执行 ${script}：APP_ENV 未设置。" >&2
    echo "        ADR-0084 决策 4：清库工具 MUST 显式要求 APP_ENV=development|test，缺失即 fail-closed。" >&2
    echo "        本脚本会不可逆地清空业务库，已零删除退出。" >&2
    echo "        如确为本地开发/演示：APP_ENV=development bash <脚本路径>" >&2
    exit 1
  fi

  local matched=1 e
  for e in $ALLOWED_APP_ENVS; do
    [ "$env" = "$e" ] && matched=0
  done
  if [ "$matched" != "0" ]; then
    echo "[guard] 拒绝执行 ${script}：APP_ENV='${env}' 不在允许集合 {${ALLOWED_APP_ENVS}}。" >&2
    echo "        ADR-0084 决策 4：非 development/test 一律 fail-closed，已零删除退出。" >&2
    exit 1
  fi

  if ! is_local_host "$host"; then
    echo "[guard] 拒绝执行 ${script}：目标 MySQL 主机 '${host}' 不是本地回环。" >&2
    echo "        ADR-0084 决策 4：「目标库无法识别 ⇒ 失败且零删除」——禁止指向共享/生产实例。" >&2
    exit 1
  fi

  echo "[guard] OK：${script}（APP_ENV=${env}，host=${host:-<本地容器>}）"
}
