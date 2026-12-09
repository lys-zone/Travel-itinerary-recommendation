-- =============================================================
-- 个性化旅游推荐与行程规划系统 —— 业务层 DDL
-- 阶段：S3.5 用户体系
-- 覆盖功能：F-01 账号、F-02 兴趣画像、F-10 收藏/评分/行为埋点
-- 说明：
--   1) 收藏与评分采用「状态表 + 行为日志」双写：
--      user_favorite / user_rating 便于列表与幂等查询，
--      interaction 追加记录全部事件，作为推荐模型的训练数据。
--   2) rec_log 是一次推荐请求的快照，离线评估与效果看板都依赖它。
-- =============================================================

USE travel_rec;

-- -------------------------------------------------------------
-- 用户账号
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user` (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    username    VARCHAR(32)     NOT NULL COMMENT '登录名',
    password    VARCHAR(100)    NOT NULL COMMENT 'BCrypt 哈希，不存明文',
    nickname    VARCHAR(32)     NULL,
    avatar      VARCHAR(255)    NULL,
    email       VARCHAR(64)     NULL,
    role        VARCHAR(16)     NOT NULL DEFAULT 'USER' COMMENT 'USER / ADMIN',
    status      TINYINT         NOT NULL DEFAULT 1 COMMENT '1 正常 0 禁用',
    created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB COMMENT='用户账号';

-- -------------------------------------------------------------
-- 用户画像（问卷标量维度）
-- 类别偏好是集合，单独落 user_interest
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_profile (
    user_id         BIGINT UNSIGNED NOT NULL,
    pace            VARCHAR(16)     NOT NULL DEFAULT 'moderate' COMMENT 'relaxed/moderate/packed',
    budget_level    VARCHAR(16)     NOT NULL DEFAULT 'medium' COMMENT 'low/medium/high',
    companion       VARCHAR(16)     NOT NULL DEFAULT 'solo' COMMENT 'solo/couple/family/friends',
    preferred_days  SMALLINT        NOT NULL DEFAULT 2 COMMENT '常用出行天数',
    start_source    VARCHAR(16)     NULL COMMENT '常用出发点来源：preset/poi/geolocation/address',
    start_key       VARCHAR(32)     NULL COMMENT '预设出发点 key，自定义为空',
    start_name      VARCHAR(128)    NULL COMMENT '出发地显示名',
    start_lng       DECIMAL(10,6)   NULL COMMENT '出发地经度',
    start_lat       DECIMAL(10,6)   NULL COMMENT '出发地纬度',
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id)
) ENGINE=InnoDB COMMENT='用户画像（问卷标量）';

-- -------------------------------------------------------------
-- 用户类别兴趣（问卷勾选 + 后续行为回写）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_interest (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT UNSIGNED NOT NULL,
    category    VARCHAR(32)     NOT NULL COMMENT '一级类别，如 风景名胜',
    weight      DECIMAL(4,3)    NOT NULL DEFAULT 1.000 COMMENT '兴趣强度 0-1',
    source      VARCHAR(16)     NOT NULL DEFAULT 'survey' COMMENT 'survey/behavior',
    updated_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_category (user_id, category)
) ENGINE=InnoDB COMMENT='用户类别兴趣';

-- -------------------------------------------------------------
-- 收藏（状态表）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_favorite (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT UNSIGNED NOT NULL,
    poi_id      BIGINT UNSIGNED NOT NULL,
    created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_poi (user_id, poi_id),
    KEY idx_user_time (user_id, created_at)
) ENGINE=InnoDB COMMENT='用户收藏';

-- -------------------------------------------------------------
-- 评分（状态表）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_rating (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT UNSIGNED NOT NULL,
    poi_id      BIGINT UNSIGNED NOT NULL,
    score       TINYINT         NOT NULL COMMENT '1-5 分',
    created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_poi (user_id, poi_id),
    KEY idx_poi (poi_id)
) ENGINE=InnoDB COMMENT='用户评分';

-- -------------------------------------------------------------
-- 行为埋点（追加日志，不做更新）
-- type: impression/click/favorite/unfavorite/rate/plan_add/plan_remove
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS interaction (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id      BIGINT UNSIGNED NULL COMMENT '未登录曝光时为空',
    poi_id       BIGINT UNSIGNED NULL,
    type         VARCHAR(20)     NOT NULL,
    score        DECIMAL(4,2)    NULL COMMENT '评分类事件的取值',
    request_id   VARCHAR(64)     NULL COMMENT '关联一次推荐请求',
    context_json JSON            NULL COMMENT '场景上下文：位置、来源页、模型版本等',
    ts           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user_ts (user_id, ts),
    KEY idx_poi_type (poi_id, type),
    KEY idx_type_ts (type, ts)
) ENGINE=InnoDB COMMENT='行为埋点日志';

-- -------------------------------------------------------------
-- 推荐请求日志（离线评估与效果看板的数据源）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS rec_log (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    request_id       VARCHAR(64)     NOT NULL,
    user_id          BIGINT UNSIGNED NULL,
    scene            VARCHAR(32)     NOT NULL COMMENT 'home/search/itinerary',
    candidates_json  JSON            NULL COMMENT '召回候选与各路得分',
    chosen_json      JSON            NULL COMMENT '最终展示顺序',
    model_version    VARCHAR(32)     NULL,
    ts               DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_request (request_id),
    KEY idx_user_ts (user_id, ts)
) ENGINE=InnoDB COMMENT='推荐请求日志';
