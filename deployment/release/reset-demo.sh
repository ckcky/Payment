#!/usr/bin/env bash
#
# reset-demo.sh —— 复位演示数据：重放建表 SQL（幂等）+ 清空事务表 + 灌确定性种子
# （商户 / 商品 / SKU 101 正价 · 102 退款 · 103 秒杀）
#
set -euo pipefail
# ⚠️ 既有缺陷修正（2026-09-26 顺带）：原写 `ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"`
# 得到的是 `deployment/release`，却又用它拼 `$ROOT_DIR/deployment/demo/reset.sh`
# ——该路径不存在，本脚本一直不可用（实测 `No such file or directory`）。
# 这里按「仓库根」口径取两级上级，与 deployment/ 下其余脚本一致。
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

# 清库环境硬门禁（ADR-0084 决策 4）：本脚本是 demo/reset.sh（fail-closed 清库）的薄包装，
# 先过门禁再 exec，避免 exec 后才发现 APP_ENV 没声明（那时错误来自子脚本，溯源更绕）。
# shellcheck source=../lib-destructive-guard.sh
source "$ROOT_DIR/deployment/lib-destructive-guard.sh"
guard_destructive_operation "release/reset-demo.sh" "${MYSQL_HOST:-}"

exec bash "$ROOT_DIR/deployment/demo/reset.sh"
