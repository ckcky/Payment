-- =============================================================================
-- Feature 041 迁移：payment 库 payments 表「当前渠道单」由数值主键改为业务单号
--
-- 作用：
--   payments.current_attempt_id（BIGINT，指向 channel_orders.id 的自增主键）
--     → 删除；
--   payments.channel_no（VARCHAR(32)，渠道网关业务单号 CH+雪花）
--     → 新增。
--
-- 为什么需要它（spec 041 / T16+T20 / ADR-0063）：
--   current_attempt_id 是**数据库自增数值主键**，它跨出了 payment 域（写进 payments 表，
--   又被 payment 侧当成「当前渠道单」的句柄去反查渠道域）。ADR-0063 的纪律是
--   「跨系统标识一律业务单号，禁止数值 ID」——数值主键一旦跨域，两个库各自的自增值
--   就会变成隐式契约，重建/迁移/对账都会踩空（历史已踩 C-12 / S21）。
--   渠道域对外身份是 channel_no（spec 037 / FR-001），payment 只该记它。
--
-- 幂等可重放：沿用 030 / 033 / 037 / 041-rename 模式（information_schema 守卫 + PREPARE 动态 SQL）。
--   · 全新库：03-payment-schema.sql 直接建出 channel_no（无 current_attempt_id），本脚本守卫 no-op；
--   · 存量库：baseline + 增量演进后仍带旧列，本脚本就地演进（删旧列、加新列）。
--   两条路径结果一致（schema-replay.sh 的 A/B 结构快照门禁据此成立）。
--
-- ⚠️ 新增列**必须带 `AFTER status`**：结构快照含 ordinal_position，
--   若把 channel_no 追加到表尾，全新库（列在 status 之后）与存量库（列在 version 之后）
--   的列序就会 diff，双路径一致性门禁立刻失败。03-payment-schema.sql 里的位置与此一致。
--
-- ⚠️ 存量不回填（系统未上线，spec 037 / D3 同口径）：老行的 channel_no 留 NULL，
--   由超时扫描/对账按业务单号重新定位，不做「拿旧自增值猜新业务单号」的伪回填。
--
-- 用法：全新库与存量库都由 reset.sh / schema-replay.sh 自动重放，无需手工执行。
-- =============================================================================

USE `payment`;

-- ① 新增 channel_no（仅当不存在时执行），位置钉在 status 之后（见上文列序说明）
SET @sql = IF (
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payments' AND COLUMN_NAME = 'channel_no') = 0,
  'ALTER TABLE payments ADD COLUMN channel_no VARCHAR(32) NULL COMMENT ''当前渠道单业务单号 CH+雪花（spec 041 / ADR-0063）'' AFTER status',
  'SELECT ''payments.channel_no 已就位（无需新增）'' AS note');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ② 删除 current_attempt_id（仅当存在时执行）——数值主键不再跨域
SET @sql = IF (
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payments' AND COLUMN_NAME = 'current_attempt_id') = 1,
  'ALTER TABLE payments DROP COLUMN current_attempt_id',
  'SELECT ''payments.current_attempt_id 已删除（无需处理）'' AS note');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
