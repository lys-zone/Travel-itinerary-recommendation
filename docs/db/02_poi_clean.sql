-- =============================================================
-- S2.5 数据清洗：字段迁移
-- 说明：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，
--       本文件由 scripts/clean_pois.py --migrate 按字段存在性逐条执行。
-- =============================================================

USE travel_rec;

-- 景点分组键：形如「杭州西湖风景名胜区」，子景点归到同一组
ALTER TABLE poi ADD COLUMN group_key VARCHAR(64) NULL COMMENT '景点分组键（主景点名）';

-- 是否为该组的代表景点。行程规划只使用代表景点，避免「上午逛中心桥、下午逛许愿长廊」
ALTER TABLE poi ADD COLUMN is_representative TINYINT NOT NULL DEFAULT 1
    COMMENT '1 代表 0 子景点';

-- 收费属性（规则估计，不代表真实票价；高德不提供门票数据）
ALTER TABLE poi ADD COLUMN fee_type TINYINT NOT NULL DEFAULT 2
    COMMENT '0 免费 1 收费 2 未知';

ALTER TABLE poi ADD KEY idx_group_key (group_key);
