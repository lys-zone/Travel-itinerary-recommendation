-- =============================================================
-- 个性化旅游推荐与行程规划系统 —— 数据层 DDL
-- 阶段：S2 数据仓库
-- 说明：本文件只包含 POI 数据仓库相关表；业务表（用户/行程/行为）
--       在后续阶段以 02_business.sql 追加，避免一次建太多未定型的表。
-- =============================================================

CREATE DATABASE IF NOT EXISTS travel_rec
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE travel_rec;

-- -------------------------------------------------------------
-- 城市（配置驱动多城市采集的基础）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS city (
    adcode      CHAR(6)      NOT NULL COMMENT '行政区划码，如 330100',
    name        VARCHAR(32)  NOT NULL COMMENT '城市名，如 杭州市',
    center_lng  DECIMAL(10,6) NULL,
    center_lat  DECIMAL(10,6) NULL,
    is_active   TINYINT      NOT NULL DEFAULT 1 COMMENT '是否纳入采集',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (adcode)
) ENGINE=InnoDB COMMENT='城市';

-- -------------------------------------------------------------
-- 区县外接矩形（采集网格的边界依据）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS district_bbox (
    adcode       CHAR(6)       NOT NULL COMMENT '区县 adcode',
    name         VARCHAR(32)   NOT NULL,
    city_adcode  CHAR(6)       NOT NULL,
    center_lng   DECIMAL(10,6) NULL,
    center_lat   DECIMAL(10,6) NULL,
    min_lng      DECIMAL(10,6) NOT NULL,
    max_lng      DECIMAL(10,6) NOT NULL,
    min_lat      DECIMAL(10,6) NOT NULL,
    max_lat      DECIMAL(10,6) NOT NULL,
    updated_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (adcode),
    KEY idx_city (city_adcode)
) ENGINE=InnoDB COMMENT='区县采集边界';

-- -------------------------------------------------------------
-- POI 主表
-- 注意：高德不提供门票价格，cost 字段语义是「人均消费」，
--       故拆为 avg_cost（高德采集）与 ticket_price（规则/人工补充）。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS poi (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    amap_id          VARCHAR(32)     NOT NULL COMMENT '高德 POI ID，幂等键',
    name             VARCHAR(128)    NOT NULL,
    typecode         VARCHAR(16)     NULL COMMENT '高德类别编码',
    category_l1      VARCHAR(32)     NULL COMMENT '一级类别',
    category_l2      VARCHAR(32)     NULL COMMENT '二级类别',
    category_l3      VARCHAR(32)     NULL COMMENT '三级类别',
    city_adcode      CHAR(6)         NULL COMMENT '市级 adcode，如 330100',
    adcode           CHAR(6)         NULL COMMENT '区县 adcode，如 330106',
    pname            VARCHAR(32)     NULL,
    cityname         VARCHAR(32)     NULL,
    adname           VARCHAR(32)     NULL,
    address          VARCHAR(255)    NULL,
    business_area    VARCHAR(64)     NULL COMMENT '商圈',
    tel              VARCHAR(64)     NULL,
    rating           DECIMAL(2,1)    NULL COMMENT '评分 0.0-5.0',
    avg_cost         DECIMAL(8,2)    NULL COMMENT '人均消费（高德 cost）',
    ticket_price     DECIMAL(8,2)    NULL COMMENT '门票价（高德不提供，后续补充）',
    open_time_raw    VARCHAR(255)    NULL COMMENT '高德原始营业时间文本',
    lng              DECIMAL(10,6)   NOT NULL,
    lat              DECIMAL(10,6)   NOT NULL,
    geohash          VARCHAR(12)     NULL COMMENT '空间索引，用于邻域召回',
    source           VARCHAR(16)     NOT NULL DEFAULT 'amap',
    raw_json         JSON            NULL COMMENT '高德原始响应片段，用于数据溯源',
    status           TINYINT         NOT NULL DEFAULT 1 COMMENT '1 上架 0 下架 2 待审核',
    created_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_amap_id (amap_id),
    KEY idx_city_cat (city_adcode, category_l1),
    KEY idx_adcode (adcode),
    KEY idx_geohash (geohash),
    KEY idx_lng_lat (lng, lat)
) ENGINE=InnoDB COMMENT='POI 主表';

-- -------------------------------------------------------------
-- POI 标签（来自 keytag/rectag，后续可用于内容召回）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS poi_tag (
    id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    poi_id  BIGINT UNSIGNED NOT NULL,
    tag     VARCHAR(32)     NOT NULL,
    weight  DECIMAL(4,3)    NOT NULL DEFAULT 1.000,
    source  VARCHAR(16)     NOT NULL DEFAULT 'amap',
    PRIMARY KEY (id),
    UNIQUE KEY uk_poi_tag (poi_id, tag),
    KEY idx_tag (tag)
) ENGINE=InnoDB COMMENT='POI 标签';

-- -------------------------------------------------------------
-- POI 图片
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS poi_photo (
    id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    poi_id  BIGINT UNSIGNED NOT NULL,
    seq     SMALLINT        NOT NULL DEFAULT 0,
    url     VARCHAR(512)    NOT NULL,
    title   VARCHAR(128)    NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_poi_seq (poi_id, seq)
) ENGINE=InnoDB COMMENT='POI 图片';

-- -------------------------------------------------------------
-- POI 营业时间（由 open_time_raw 解析，解析失败的只保留原文）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS poi_hours (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    poi_id     BIGINT UNSIGNED NOT NULL,
    weekday    TINYINT         NOT NULL COMMENT '1=周一 ... 7=周日',
    open_time  TIME            NULL,
    close_time TIME            NULL,
    is_closed  TINYINT         NOT NULL DEFAULT 0 COMMENT '1 表示当日闭馆',
    PRIMARY KEY (id),
    UNIQUE KEY uk_poi_weekday (poi_id, weekday)
) ENGINE=InnoDB COMMENT='POI 营业时间';

-- -------------------------------------------------------------
-- 采集网格任务（断点续采 + 幂等）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS collect_task (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id           BIGINT UNSIGNED NULL,
    city_adcode      CHAR(6)      NOT NULL,
    district_adcode  CHAR(6)      NOT NULL,
    grid_key         VARCHAR(24)  NOT NULL COMMENT 'lat,lng 四位小数',
    pt_lng           DECIMAL(10,6) NOT NULL,
    pt_lat           DECIMAL(10,6) NOT NULL,
    radius           INT           NOT NULL,
    types            VARCHAR(255)  NOT NULL,
    page_done        INT           NOT NULL DEFAULT 0 COMMENT '已完成页数',
    fetched          INT           NOT NULL DEFAULT 0 COMMENT '累计入库条数',
    status           VARCHAR(16)   NOT NULL DEFAULT 'pending' COMMENT 'pending/done/failed',
    error_msg        VARCHAR(500)  NULL,
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_grid (district_adcode, grid_key, radius, types),
    KEY idx_status (status),
    KEY idx_run (run_id)
) ENGINE=InnoDB COMMENT='采集网格任务';

-- -------------------------------------------------------------
-- 采集批次（统计配额消耗，写进验证报告）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS collect_run (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    city_adcode CHAR(6)     NOT NULL,
    types       VARCHAR(255) NOT NULL,
    total_calls INT          NOT NULL DEFAULT 0,
    total_pois  INT          NOT NULL DEFAULT 0,
    status      VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT 'running/done/failed/aborted',
    note        VARCHAR(255) NULL,
    started_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at DATETIME     NULL,
    PRIMARY KEY (id),
    KEY idx_city_time (city_adcode, started_at)
) ENGINE=InnoDB COMMENT='采集批次';
