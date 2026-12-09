-- ============================================================
-- 第四版支付链路种子数据（商品与 SKU）
-- 适用：已有 MySQL 数据卷的环境
-- 特性：按商品标题 + SKU 名称判重，可重复执行
-- 说明：金额单位为分；门票关联真实 POI（灵隐寺 23882 / 雷峰塔 29605）
-- ============================================================

INSERT INTO `product` (`type`, `title`, `subtitle`, `cover_url`, `description`, `status`)
SELECT 'TICKET', '灵隐寺门票', '飞来峰景区 · 灵隐寺', 
       'http://store.is.autonavi.com/showpic/4aa0a6a1b6ee72c9833441f363cbb43a',
       '含灵隐寺与飞来峰景区入园，下单后生成核销码，凭码入园。', 1
WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE `title` = '灵隐寺门票');

INSERT INTO `product` (`type`, `title`, `subtitle`, `cover_url`, `description`, `status`)
SELECT 'TICKET', '雷峰塔景区门票', '西湖十景 · 雷峰夕照',
       'http://store.is.autonavi.com/showpic/58fbc3bf5460862ef2056ae1aa053754',
       '雷峰塔景区成人门票，含登塔，下单后生成核销码。', 1
WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE `title` = '雷峰塔景区门票');

INSERT INTO `product` (`type`, `title`, `subtitle`, `cover_url`, `description`, `status`)
SELECT 'PACKAGE', '杭州一日游套餐', '灵隐寺 + 雷峰塔 · 含讲解',
       'http://store.is.autonavi.com/showpic/df5fc383b00d7a4ac2948df8abbb9094',
       '一日游套餐，含灵隐寺、雷峰塔门票与中文讲解，下单后生成核销码。', 1
WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE `title` = '杭州一日游套餐');

INSERT INTO `product` (`type`, `title`, `subtitle`, `cover_url`, `description`, `status`)
SELECT 'UNLOCK', '深度行程解锁', '精装行程 · PDF 导出 · 专属路线',
       NULL,
       '解锁虚拟权益：精装行程、PDF 导出与专属路线，支付成功后立即生效。', 1
WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE `title` = '深度行程解锁');

SET @p_ticket_lingyin := (SELECT `id` FROM `product` WHERE `title` = '灵隐寺门票' ORDER BY `id` LIMIT 1);
SET @p_ticket_leifeng := (SELECT `id` FROM `product` WHERE `title` = '雷峰塔景区门票' ORDER BY `id` LIMIT 1);
SET @p_package := (SELECT `id` FROM `product` WHERE `title` = '杭州一日游套餐' ORDER BY `id` LIMIT 1);
SET @p_unlock := (SELECT `id` FROM `product` WHERE `title` = '深度行程解锁' ORDER BY `id` LIMIT 1);

-- 深度行程解锁商品绑定固定权益编码（列由 migrate_v4_5.sql 添加，执行顺序需保证迁移在前）
UPDATE `product` SET `entitlement_code` = 'ITINERARY_GUIDE'
WHERE `id` = @p_unlock AND (@p_unlock IS NOT NULL);

INSERT INTO `product_sku` (`product_id`, `name`, `price_cent`, `stock`, `limit_per_user`, `poi_id`, `valid_days`, `status`)
SELECT @p_ticket_lingyin, '成人票', 4500, 800, 4, 23882, 2, 1
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` WHERE `product_id` = @p_ticket_lingyin AND `name` = '成人票');

INSERT INTO `product_sku` (`product_id`, `name`, `price_cent`, `stock`, `limit_per_user`, `poi_id`, `valid_days`, `status`)
SELECT @p_ticket_lingyin, '学生票', 2500, 300, 2, 23882, 2, 1
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` WHERE `product_id` = @p_ticket_lingyin AND `name` = '学生票');

INSERT INTO `product_sku` (`product_id`, `name`, `price_cent`, `stock`, `limit_per_user`, `poi_id`, `valid_days`, `status`)
SELECT @p_ticket_leifeng, '成人票', 4000, 600, 4, 29605, 1, 1
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` WHERE `product_id` = @p_ticket_leifeng AND `name` = '成人票');

INSERT INTO `product_sku` (`product_id`, `name`, `price_cent`, `stock`, `limit_per_user`, `poi_id`, `valid_days`, `status`)
SELECT @p_package, '双人套餐', 39900, 100, 2, NULL, 7, 1
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` WHERE `product_id` = @p_package AND `name` = '双人套餐');

INSERT INTO `product_sku` (`product_id`, `name`, `price_cent`, `stock`, `limit_per_user`, `poi_id`, `valid_days`, `status`)
SELECT @p_unlock, '永久解锁', 1990, 999999, 1, NULL, NULL, 1
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` WHERE `product_id` = @p_unlock AND `name` = '永久解锁');
