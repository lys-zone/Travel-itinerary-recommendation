-- =============================================================
-- 个性化旅游推荐与行程规划系统 —— 公开签到数据集 DDL
-- 阶段：S4 推荐算法（数据准备）
-- 说明：
--   1) 本文件只建表，不含数据。数据由 scripts/ingest_checkin.py
--      从 data/raw/checkin/ 下的原始文件导入，可复现。
--   2) 签到数据只用于推荐模型的训练与离线评测，不参与国内 POI 展示。
--   3) ts 统一按 UTC 存储（原始数据自带时区，导入时已归一为 UTC）。
-- =============================================================

USE travel_rec;

-- -------------------------------------------------------------
-- 签到事件（统一 user–POI–timestamp 结构）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS checkin (
    id        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    dataset   VARCHAR(16)     NOT NULL COMMENT '数据集标识，如 gowalla',
    user_key  VARCHAR(32)     NOT NULL COMMENT '数据集内用户标识',
    poi_key   VARCHAR(40)     NOT NULL COMMENT '数据集内地点标识',
    ts        DATETIME        NOT NULL COMMENT '签到时间（UTC）',
    lat       DECIMAL(9,6)    NULL,
    lng       DECIMAL(9,6)    NULL,
    PRIMARY KEY (id),
    KEY idx_ds_user_ts (dataset, user_key, ts),
    KEY idx_ds_poi (dataset, poi_key)
) ENGINE=InnoDB COMMENT='公开签到事件（训练与离线评测）';

-- -------------------------------------------------------------
-- 数据集元信息（溯源与统计口径）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS dataset_meta (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    dataset       VARCHAR(32)     NOT NULL,
    source        VARCHAR(255)    NOT NULL COMMENT '下载地址',
    license       VARCHAR(255)    NULL COMMENT '许可与引用要求',
    raw_rows      BIGINT          NULL COMMENT '原始行数',
    kept_rows     BIGINT          NULL COMMENT '过滤后行数',
    user_cnt      INT             NULL,
    poi_cnt       INT             NULL,
    filter_rule   VARCHAR(255)    NULL COMMENT '过滤口径',
    downloaded_at DATETIME        NULL,
    remark        VARCHAR(500)    NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_dataset (dataset)
) ENGINE=InnoDB COMMENT='数据集元信息';
