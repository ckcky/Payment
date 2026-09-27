#!/usr/bin/env bash
# =============================================================================
# deployment/lib-destructive-guard.sh —— 破坏性操作的环境守卫（spec 041 / T20；SC-012）
#
# 背景：本仓库有若干脚本会**不可逆**地清空业务库：
#   - demo/reset.sh                    重放 schema + TRUNCATE 8 个业务库
#   - demo/truncate-transactional.py   TRUNCATE 各库事务表
#   - schema-replay.sh                 DROP DATABASE 全部用户库后重建
# 它们只服务于「本地开发 / 演示 / CI」三类一次性环境。spec 041 §非目标明确
# 「不进行生产数据迁移、灰度发布、旧 API 兼容或**真实环境清库**」；
# SC-012 的验收口径是「**非开发环境拒绝**」。
# 若有人在对准预发/生产的会话里误跑，损失不可逆且无法回滚 ⇒ 这里做一道显式守卫。
#
# 用法（source 后调用；命中即 exit 1）：
#   source "$(dirname "$0")/lib-destructive-guard.sh"
#   guard_destructive_operation "reset.sh"
#   guard_destructive_operation "schema-replay.sh" "$HOST_ARG"   # 需要校验连接目标主机时传入
#
# 判定口径（任一命中即拒绝）：
#   1) PAYMENT_ENV 被显式声明为**非**开发环境（prod/production/staging/stg/uat/pre/online）；
#   2) 目标 MySQL 主机不是本地回环（localhost / 127.0.0.1 / ::1 / 空）。
# 放行口径：PAYMENT_ENV 未设置，或取值属于 dev/demo/local/test/ci。
# 逃生舱：PAYMENT_DESTRUCTIVE=1（人工确认为一次性环境时才用；会打印 WARN 留痕）。
# =============================================================================

DEV_ENVS="dev demo local test ci"

is_local_host() {
  case "${1:-}" in
    ''|localhost|127.0.0.1|::1) return 0 ;;
    *) return 1 ;;
  esac
}

guard_destructive_operation() {
  local script="${1:?guard_destructive_operation <script-name> [<mysql-host>]}"
  local host="${2:-}"

  if [ "${PAYMENT_DESTRUCTIVE:-}" = "1" ]; then
    echo "[guard] WARN：PAYMENT_DESTRUCTIVE=1 —— 已人工放行破坏性操作（${script}，host=${host:-<本地容器>}）" >&2
    return 0
  fi

  local env="${PAYMENT_ENV:-}"
  if [ -n "$env" ]; then
    local matched=1 e
    for e in $DEV_ENVS; do
      [ "$env" = "$e" ] && matched=0
    done
    if [ "$matched" != "0" ]; then
      echo "[guard] 拒绝执行 ${script}：PAYMENT_ENV='${env}' 不是开发环境（允许：${DEV_ENVS}）。" >&2
      echo "        本脚本会不可逆地清空业务库；spec 041 §非目标禁止真实环境清库。" >&2
      echo "        若确为一次性环境，请显式设置 PAYMENT_DESTRUCTIVE=1 重跑。" >&2
      exit 1
    fi
  fi

  if ! is_local_host "$host"; then
    echo "[guard] 拒绝执行 ${script}：目标 MySQL 主机 '${host}' 不是本地回环。" >&2
    echo "        本脚本会 DROP/TRUNCATE 该实例上的全部业务库，禁止指向共享或生产实例。" >&2
    echo "        若确为一次性环境，请显式设置 PAYMENT_DESTRUCTIVE=1 重跑。" >&2
    exit 1
  fi

  echo "[guard] OK：${script}（env=${env:-<未设置>}，host=${host:-<本地容器>}）"
}
