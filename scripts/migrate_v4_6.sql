-- ============================================================
-- 4.6 社区已购晒单（可重复执行）
-- post.order_id：关联的已完成订单
-- post.verified_purchase：1=已购晒单，列表/详情展示徽标
-- ============================================================

SET @ddl := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `post` ADD COLUMN `order_id` bigint NULL COMMENT ''关联的已完成订单 ID'' AFTER `user_id`',
    'SELECT 1')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'post' AND column_name = 'order_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `post` ADD COLUMN `verified_purchase` tinyint NOT NULL DEFAULT 0 COMMENT ''1=已购晒单'' AFTER `order_id`',
    'SELECT 1')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'post' AND column_name = 'verified_purchase');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
