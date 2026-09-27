#!/usr/bin/env python3
"""
truncate-transactional.py —— 演示环境「轻度复位」：只清空事务表，保留主数据与科目预设。

与 reset.sh 的区别（两者互补，不要混用）：
  - reset.sh                   重度复位：DROP 全部业务库 → 重放 deployment/schema/*.sql → 重灌种子。
                               结果最干净，但耗时较长，且 merchant 的内存仓储会一并清空需重建。
  - truncate-transactional.py  轻度复位：仅 TRUNCATE 各库的事务表，**保留 ledger.accounts 科目预设**
                               与 merchant 内存仓储。适合「刚跑完一轮链路演示，想快速再来一次」。

前置条件：
  1) MySQL 已在 localhost:3306 监听（docker compose 或本机 MySQL 均可），且各业务库已建。
     库不存在时跳过该库（不中断整个脚本）。
  2) 安装依赖：pip install pymysql
  3) 连接参数写死为 root/root（与 deployment/docker-compose.yml 一致），如需修改请改下方 connect()。

用法：
  APP_ENV=development python deployment/demo/truncate-transactional.py

  ⚠️ APP_ENV 是**必需**的（ADR-0084 决策 4 的 fail-closed 硬门禁）：缺失或非
  development/test 一律拒绝且零删除；目标 MySQL 主机必须是本地回环。

注意：本脚本会关闭外键检查以绕过 TRUNCATE 的顺序约束，执行期间不要并发写入。
"""

import os
import sys

# 清库环境硬门禁（ADR-0084 决策 4；spec 041 / T20；SC-012）：fail-closed。
# 必须**显式**要求 APP_ENV=development|test —— 缺失或为其他值一律拒绝且零删除。
# 与 deployment/lib-destructive-guard.sh 同口径（bash 侧三处入口共用同一实现）。
# ⚠️ 本段刻意排在 `import pymysql` **之前**：依赖缺失（ModuleNotFoundError）不应抢先于安全门禁，
#    否则门禁是否生效就取决于运行环境有没有装 pymysql。
_ALLOWED_APP_ENVS = ('development', 'test')
_HOST = os.environ.get('MYSQL_HOST', 'localhost')
_ENV = os.environ.get('APP_ENV', '')
_LOCAL_HOSTS = ('', 'localhost', '127.0.0.1', '::1')
if not _ENV:
    sys.exit('[guard] 拒绝执行 truncate-transactional.py：APP_ENV 未设置。\n'
             '        ADR-0084 决策 4：清库工具 MUST 显式要求 APP_ENV=development|test，缺失即 fail-closed。\n'
             '        本脚本会不可逆地 TRUNCATE 业务表，已零删除退出。\n'
             '        如确为本地开发/演示：APP_ENV=development python deployment/demo/truncate-transactional.py')
elif _ENV not in _ALLOWED_APP_ENVS:
    sys.exit(f"[guard] 拒绝执行 truncate-transactional.py：APP_ENV='{_ENV}' 不在允许集合 "
             f"{{{', '.join(_ALLOWED_APP_ENVS)}}}。\n"
             f"        ADR-0084 决策 4：非 development/test 一律 fail-closed，已零删除退出。")
elif _HOST not in _LOCAL_HOSTS:
    sys.exit(f"[guard] 拒绝执行 truncate-transactional.py：目标 MySQL 主机 '{_HOST}' 不是本地回环。\n"
             f"        ADR-0084 决策 4：「目标库无法识别 ⇒ 失败且零删除」——禁止指向共享/生产实例。")
else:
    print(f'[guard] OK：truncate-transactional.py（APP_ENV={_ENV}，host={_HOST}）')

import pymysql  # noqa: E402 —— 刻意置于安全门禁之后（见上方说明）

# (db, [tables]) —— 只列事务表；主数据表（如 ledger.accounts、catalog 的字典表）不在此列。
# 注意：Feature 015（ADR-0064）后 refund 库已退役，退款 4 表全部位于 payment 库。
plan = {
    'catalog': ['products', 'skus'],
    'order': ['order_items', 'orders', 'transactions'],
    'payment': [
        # spec 041：渠道单表已由 payment_attempts 正名为 channel_orders（041-channel-orders-rename.sql）。
        # 两个名字都列：reset.sh 跑完增量后只会有 channel_orders，但**表改名时清单必须同时含旧名**
        # ——老数据卷可能残留旧名空表（skill `payment-schema-change-verify` §4.7 的实测教训）。
        # 缺表由下方 try/except 跳过并打印，不会报错。
        'channel_orders', 'payment_attempts', 'payments',
        'refunds', 'refund_items', 'refund_intake_locks', 'refund_post_process_attempts',
    ],
    'fulfillment': ['fulfillments'],
    'entitlement': ['entitlements'],
    'reconciliation': [
        # 对账差异内嵌在批次行中（无独立 differences 表），只清批次即可
        'reconciliation_batches',
        'audit_batches', 'audit_differences', 'audit_adjustments',
    ],
    'settlement': ['settlement_items', 'settlement_batches'],
    'ledger': ['ledger_entries', 'postings'],
}

conn = pymysql.connect(host=_HOST, port=3306, user='root', password='root', connect_timeout=5)
cur = conn.cursor()
cur.execute(
    "SELECT schema_name FROM information_schema.schemata "
    "WHERE schema_name IN (%s)" % ",".join(["%s"] * len(plan)),
    tuple(plan.keys()),
)
existing_dbs = {row[0] for row in cur.fetchall()}
for db, tables in plan.items():
    if db not in existing_dbs:
        print(f"skip {db}: database not found")
        continue
    cur.execute(f"USE `{db}`")
    cur.execute("SET FOREIGN_KEY_CHECKS=0")
    for t in tables:
        try:
            cur.execute(f"TRUNCATE TABLE `{t}`")
            print(f"truncated {db}.{t}")
        except Exception as e:
            print(f"skip {db}.{t}: {e}")
    cur.execute("SET FOREIGN_KEY_CHECKS=1")
conn.commit()
conn.close()
print("CLEANUP DONE")
