-- ============================================================
-- 4.5 权益内容门禁（可重复执行）
-- product.entitlement_code：商品发货时使用的权益编码，为空回落 UNLOCK_{productId}
-- itinerary.is_premium / guide_content：付费深度行程与攻略正文
-- ============================================================

SET @ddl := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `product` ADD COLUMN `entitlement_code` varchar(64) NULL COMMENT ''权益编码，为空时回落 UNLOCK_{productId}'' AFTER `type`',
    'SELECT 1')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'product' AND column_name = 'entitlement_code');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `itinerary` ADD COLUMN `is_premium` tinyint NOT NULL DEFAULT 0 COMMENT ''1=付费深度行程'' AFTER `status`',
    'SELECT 1')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'itinerary' AND column_name = 'is_premium');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `itinerary` ADD COLUMN `guide_content` mediumtext NULL COMMENT ''深度攻略正文，locked 时不返回'' AFTER `is_premium`',
    'SELECT 1')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'itinerary' AND column_name = 'guide_content');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 深度行程解锁商品绑定固定权益编码，历史订单已生成的 UNLOCK_4 仍按商品维度有效
UPDATE `product`
SET `entitlement_code` = 'ITINERARY_GUIDE'
WHERE `title` = '深度行程解锁'
  AND (`entitlement_code` IS NULL OR `entitlement_code` = '');
