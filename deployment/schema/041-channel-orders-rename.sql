-- =============================================================================
-- Feature 041 迁移：payment 库 payment_attempts → channel_orders（渠道单正名）
--
-- 作用：
--   把 payment_attempts 表重命名为 channel_orders，让库表名与重构后的领域口径一致
--   ——这张表记的是**渠道层的订单**（一次渠道交互的事实载体），不是「支付单的尝试记录」。
--
-- 为什么需要它（spec 041 / D1）：
--   重构前渠道单的领域模型（PaymentAttempt）与表（payment_attempts）都挂在 payment 域，
--   由 PaymentPersistence 在同一事务里代开、代收敛、代落库；
--   重构后它归渠道网关域（ChannelOrder / ChannelOrderRepository /
--   channelgateway.infra.persistence），表名也必须跟着正名——
--   否则「payment_xxx 表由渠道域独占写」这句话在库里就是自相矛盾的。
--
-- 幂等可重放：沿用 030 / 033 / 037 模式（information_schema 守卫 + PREPARE 动态 SQL）。
--   · 全新库：03-payment-schema.sql 先建出 payment_attempts，本脚本在最后把它改名；
--   · 存量库：baseline + 增量演进后同样落在 payment_attempts，本脚本改名收敛。
--   两条路径结果一致（schema-replay.sh 的 A/B 结构快照门禁据此成立）。
--
-- 🔴 步骤 ②「新旧并存 ⇒ 清理旧壳」是**幂等自检必需的**（spec 041 / T20 实测补齐）：
--   03-payment-schema.sql 仍以旧名 payment_attempts 建表（016 / 018 / 030 / 037 四个
--   历史增量都按旧名 ALTER，改全量名会连锁打破它们的守卫），靠本脚本改名收敛。
--   于是「同一台服务器连跑两遍全量+增量」时：第 1 遍把旧表改名成 channel_orders，
--   第 2 遍的全量又按旧名建出一张**空壳** payment_attempts，而 ① 因新表已存在而 no-op
--   ⇒ 快照里新旧并存，`S_A != S_A'` 幂等自检红（改造前实测即红，属旧 041 遗留）。
--   清理判据严格限定为「新旧并存 **且** 旧表 0 行」：旧表此时必是刚建出的空壳；
--   **非空则拒绝删除**（fail-safe，不静默丢数据），只打提示让人工核对。
--
-- ⚠️ 索引名**刻意不改**（仍是 uk_attempts_channel_no / idx_attempts_payment_no 等）：
--   RENAME TABLE 不迁移索引名，而存量库的索引是 016 / 037 用旧表名加上去的。
--   若这里顺手把索引名改成 uk_channel_orders_*，全新库与存量库的结构快照就会 diff，
--   schema-replay.sh 的双路径一致性门禁立刻失败。索引名是表内命名空间，与表名无关。
--
-- 用法：全新库与存量库都由 reset.sh / schema-replay.sh 自动重放，无需手工执行。
-- =============================================================================

USE `payment`;

-- ① 重命名（仅当「旧表在、新表不在」时执行）——把两条路径都收敛到 channel_orders
SET @sql = IF (
  (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_orders') = 0
  AND (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment_attempts') = 1,
  'RENAME TABLE payment_attempts TO channel_orders',
  'SELECT ''channel_orders 已就位（无需重命名）'' AS note');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ② 清理「新旧并存」的空壳旧表（见文件头 🔴 段：幂等自检必需）
SET @has_new = (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_orders');
SET @has_legacy = (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment_attempts');

-- 旧表存在时才去数行数（表不存在时直接 SELECT 会报 1146）
SET @legacy_rows = -1;
SET @sql = IF(@has_legacy = 1,
  'SELECT COUNT(*) INTO @legacy_rows FROM payment_attempts',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF(@has_legacy = 1 AND @has_new = 1 AND @legacy_rows = 0,
  'DROP TABLE payment_attempts',
  IF(@has_legacy = 1 AND @has_new = 1,
     'SELECT ''⚠️ payment_attempts 非空且 channel_orders 已存在——拒绝自动删除，请人工核对后处置'' AS warning',
     'SELECT ''无需清理 payment_attempts'' AS note'));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
