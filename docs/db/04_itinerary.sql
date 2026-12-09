-- =============================================================
-- 个性化旅游推荐与行程规划系统 —— 行程规划 DDL
-- 阶段：S5 行程规划（TD-12）
-- 覆盖功能：F-06 行程生成、F-07 行程编辑、F-08 行程分享
-- 说明：
--   1) itinerary 保存「生成时的画像快照」。行程一旦生成即为静态结果，
--      用户之后修改问卷不会改变历史行程；行程向导页的临时覆盖（TD-33）
--      只写入本表，不回写 user_profile。
--   2) 住宿不单独建表：每晚一个 item_type='lodging' 的条目挂在当天末尾，
--      stay_minutes=0 不占游玩时长；次日首条 item 的 from_poi_id 指向该酒店，
--      作为次日出发起点（TD-34）。相邻日复用同一酒店即两天的 lodging/from 指向同一 poi_id。
--   3) travel_matrix 为同城 POI 对的路径缓存。source 区分球面估算与高德真实路径，
--      TD-35 两步替换时同表共存，按 source 过滤/覆盖即可。
-- =============================================================

USE travel_rec;

-- -------------------------------------------------------------
-- 行程主表（一次生成 = 一条记录）
-- days 为游玩天数，nights 为住宿晚数，两者独立：
-- 常见 4 天 3 晚（days=4, nights=3），也允许「3 天 4 夜」（days=3, nights=4）。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS itinerary (
    id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id              BIGINT UNSIGNED NOT NULL,
    city_adcode          CHAR(6)         NOT NULL DEFAULT '330100' COMMENT '城市 adcode，当前仅杭州 330100',
    title                VARCHAR(64)     NULL COMMENT '标题，默认「杭州N日游」',
    start_date           DATE            NOT NULL COMMENT '出发日期',
    days                 SMALLINT        NOT NULL COMMENT '游玩天数 1-15',
    nights               SMALLINT        NOT NULL COMMENT '住宿晚数，可独立于 days',
    pace                 VARCHAR(16)     NOT NULL DEFAULT 'moderate' COMMENT 'relaxed/moderate/packed（快照）',
    budget_level         VARCHAR(16)     NOT NULL DEFAULT 'medium' COMMENT 'low/medium/high（快照）',
    budget_amount        DECIMAL(10,2)   NULL COMMENT '自定义总预算，非空时优先于 budget_level',
    companion            VARCHAR(16)     NOT NULL DEFAULT 'solo' COMMENT 'solo/couple/family/friends（快照）',
    interests            JSON            NULL COMMENT '兴趣一级类别快照，如 ["风景名胜","餐饮服务"]',
    params_json          JSON            NULL COMMENT '生成参数快照（必去点/指定酒店/日预算等），用于复现与排查',
    total_cost           DECIMAL(10,2)   NULL COMMENT '预计总花费＝门票+餐饮+住宿+城内交通',
    total_travel_minutes INT             NULL COMMENT '城内交通总耗时（分钟）',
    total_distance_m     INT             NULL COMMENT '城内交通总里程（米）',
    status               VARCHAR(16)     NOT NULL DEFAULT 'generated' COMMENT 'draft/generated/failed',
    algo_version         VARCHAR(32)     NULL COMMENT '生成算法版本，如 top-tw-v1',
    request_hash         CHAR(32)        NULL COMMENT '生成请求指纹，用于相同参数去重（幂等）',
    share_token          CHAR(32)        NULL COMMENT '只读分享 token，未分享为 NULL',
    share_views          INT             NOT NULL DEFAULT 0 COMMENT '分享页累计访问次数（只读页每次加载 +1）',
    share_expires_at     DATETIME        NULL COMMENT '分享链接过期时间，未分享为 NULL',
    created_at           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_share_token (share_token),
    KEY idx_user_time (user_id, created_at),
    KEY idx_user_hash (user_id, request_hash, created_at)
) ENGINE=InnoDB COMMENT='行程（生成时画像快照）';

-- -------------------------------------------------------------
-- 行程条目（一天内按 seq 排序）
-- item_type:
--   visit  景点/科教/购物等游玩点
--   meal   餐饮
--   lodging 当晚住宿（每天最多 1 条，挂当天末尾）
-- from_poi_id 为「上一站」，当天首条为当日起点（上一晚酒店或城市中心）；
-- 不允许为空但可指向虚拟起点（用 poi_id=0 表示城市中心，便于首条时间计算）。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS itinerary_item (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    itinerary_id      BIGINT UNSIGNED NOT NULL,
    day_index         SMALLINT        NOT NULL COMMENT '第几天，从 1 开始',
    seq               SMALLINT        NOT NULL COMMENT '当天顺序，从 1 开始',
    poi_id            BIGINT UNSIGNED NOT NULL COMMENT '站点 POI，0 表示城市中心虚拟起点',
    item_type         VARCHAR(16)     NOT NULL DEFAULT 'visit' COMMENT 'visit/meal/lodging',
    from_poi_id       BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '上一站 POI，0 表示城市中心',
    arrive_time       TIME            NULL COMMENT '到达时间',
    leave_time        TIME            NULL COMMENT '离开时间 = 到达 + 停留',
    stay_minutes      SMALLINT        NOT NULL DEFAULT 0 COMMENT '停留时长（TD-40 类别先验）',
    travel_minutes    SMALLINT        NOT NULL DEFAULT 0 COMMENT '从上一站到本站的交通耗时',
    travel_distance_m INT             NOT NULL DEFAULT 0 COMMENT '从上一站到本站的距离（米）',
    travel_cost       DECIMAL(8,2)    NOT NULL DEFAULT 0.00 COMMENT '本段交通费',
    cost_estimate     DECIMAL(8,2)    NULL COMMENT '该站消费估算（门票/餐饮/住宿），详情回显用',
    travel_mode       VARCHAR(16)     NOT NULL DEFAULT 'estimate' COMMENT 'estimate/amap_driving/amap_walking/transit',
    locked            TINYINT         NOT NULL DEFAULT 0 COMMENT '用户锁定，整体重算时保留',
    created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_itin_day_seq (itinerary_id, day_index, seq),
    KEY idx_poi (poi_id)
) ENGINE=InnoDB COMMENT='行程条目';

-- -------------------------------------------------------------
-- POI 间路径缓存
-- 主键即「有向边 + 出行方式」，双向需写两行（或应用层取 min）。
-- source=estimate 为球面距离估算，source=amap 为高德路径矩阵真实值。
-- TD-13 的 key 版本化在 Redis 侧用前缀 travel:{version}:{from}:{to}:{mode}，
-- 本表通过 source + updated_at 支持整体或按来源失效。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS travel_matrix (
    from_poi_id  BIGINT UNSIGNED NOT NULL,
    to_poi_id    BIGINT UNSIGNED NOT NULL,
    mode         VARCHAR(16)     NOT NULL DEFAULT 'driving' COMMENT 'driving/walking/transit',
    duration_sec INT             NOT NULL COMMENT '耗时（秒）',
    distance_m   INT             NOT NULL COMMENT '距离（米）',
    source       VARCHAR(16)     NOT NULL DEFAULT 'estimate' COMMENT 'estimate/amap',
    updated_at   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (from_poi_id, to_poi_id, mode),
    KEY idx_updated (updated_at),
    KEY idx_source (source)
) ENGINE=InnoDB COMMENT='POI 间路径缓存';
