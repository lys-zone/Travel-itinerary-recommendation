-- ============================================================
-- 第三版社区表增量迁移
-- 适用：已有 MySQL 数据卷的环境升级
-- 特性：可重复执行，不删除、不覆盖已有数据
-- 全新环境由 deploy/initdb/01_schema.sql.gz 自动建表
-- ============================================================

CREATE TABLE IF NOT EXISTS `post` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL COMMENT '作者用户 ID',
  `title` varchar(100) NOT NULL COMMENT '标题',
  `content` text NOT NULL COMMENT '正文',
  `cover_url` varchar(512) DEFAULT NULL COMMENT '封面图，取第一张图',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 正常 0 隐藏 2 待审核',
  `like_count` int NOT NULL DEFAULT '0' COMMENT '点赞数',
  `comment_count` int NOT NULL DEFAULT '0' COMMENT '评论数',
  `view_count` int NOT NULL DEFAULT '0' COMMENT '浏览数',
  `deleted` tinyint NOT NULL DEFAULT '0' COMMENT '0 未删除 1 已删除',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_time` (`status`,`created_at`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='社区帖子';

CREATE TABLE IF NOT EXISTS `post_image` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `post_id` bigint unsigned NOT NULL,
  `seq` smallint NOT NULL DEFAULT '0' COMMENT '图片顺序，从 0 开始',
  `url` varchar(512) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_post_seq` (`post_id`,`seq`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='帖子图片';

CREATE TABLE IF NOT EXISTS `post_poi` (
  `post_id` bigint unsigned NOT NULL,
  `poi_id` bigint unsigned NOT NULL,
  PRIMARY KEY (`post_id`,`poi_id`),
  KEY `idx_poi` (`poi_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='帖子关联 POI';

CREATE TABLE IF NOT EXISTS `post_like` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `post_id` bigint unsigned NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_post_user` (`post_id`,`user_id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='帖子点赞';

CREATE TABLE IF NOT EXISTS `comment_info` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `target_type` varchar(8) NOT NULL COMMENT 'POST / POI',
  `target_id` bigint unsigned NOT NULL COMMENT '帖子 ID 或 POI ID',
  `user_id` bigint unsigned NOT NULL COMMENT '评论人',
  `parent_id` bigint unsigned NOT NULL DEFAULT '0' COMMENT '父评论 ID，0 为一级评论',
  `reply_to_user_id` bigint unsigned DEFAULT NULL COMMENT '回复的目标用户',
  `content` varchar(1000) NOT NULL COMMENT '评论内容',
  `like_count` int NOT NULL DEFAULT '0',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 正常 0 隐藏',
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_target_time` (`target_type`,`target_id`,`created_at`),
  KEY `idx_parent` (`parent_id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='帖子/POI 统一评论';

CREATE TABLE IF NOT EXISTS `comment_like` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `comment_id` bigint unsigned NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_comment_user` (`comment_id`,`user_id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='评论点赞';

CREATE TABLE IF NOT EXISTS `notification` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL COMMENT '接收人',
  `type` varchar(32) NOT NULL COMMENT 'COMMENT / POST_LIKE / SYSTEM',
  `target_type` varchar(16) DEFAULT NULL COMMENT 'POST / POI / COMMENT',
  `target_id` bigint unsigned DEFAULT NULL,
  `actor_id` bigint unsigned DEFAULT NULL COMMENT '触发人',
  `content` varchar(255) DEFAULT NULL,
  `read_flag` tinyint NOT NULL DEFAULT '0' COMMENT '0 未读 1 已读',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_read_time` (`user_id`,`read_flag`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站内通知';

-- V3-07: rec_log 增加推荐上下文，记录 search_backend=es/mysql 等信息
SET @context_col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'rec_log'
      AND COLUMN_NAME = 'context_json'
);
SET @context_ddl := IF(
    @context_col_exists = 0,
    'ALTER TABLE rec_log ADD COLUMN context_json JSON NULL COMMENT ''推荐上下文，如 search_backend''',
    'SELECT 1'
);
PREPARE context_stmt FROM @context_ddl;
EXECUTE context_stmt;
DEALLOCATE PREPARE context_stmt;

-- V3-09: interaction 增加 MQ 事件幂等键，消费重投不重复入库
SET @event_col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'interaction'
      AND COLUMN_NAME = 'event_id'
);
SET @event_col_ddl := IF(
    @event_col_exists = 0,
    'ALTER TABLE interaction ADD COLUMN event_id varchar(64) NULL COMMENT ''MQ 事件幂等键'' AFTER id',
    'SELECT 1'
);
PREPARE event_col_stmt FROM @event_col_ddl;
EXECUTE event_col_stmt;
DEALLOCATE PREPARE event_col_stmt;

SET @event_idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'interaction'
      AND INDEX_NAME = 'uk_event_id'
);
SET @event_idx_ddl := IF(
    @event_idx_exists = 0,
    'ALTER TABLE interaction ADD UNIQUE KEY uk_event_id (event_id)',
    'SELECT 1'
);
PREPARE event_idx_stmt FROM @event_idx_ddl;
EXECUTE event_idx_stmt;
DEALLOCATE PREPARE event_idx_stmt;
