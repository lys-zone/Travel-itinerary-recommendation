-- V4-09 智能助手长对话（可重复执行）
CREATE TABLE IF NOT EXISTS `assistant_conversation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '归属用户',
  `title` varchar(64) NOT NULL COMMENT '标题默认取首条消息',
  `active_itinerary_id` bigint NULL COMMENT '当前对话正在讨论的行程',
  `state_json` json NULL COMMENT '对话状态，如 lastPlanText',
  `summary` text NULL COMMENT '长对话摘要，预留压缩用',
  `last_message_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_conversation_user_last` (`user_id`, `last_message_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能助手对话';

CREATE TABLE IF NOT EXISTS `assistant_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `conversation_id` bigint NOT NULL,
  `role` varchar(16) NOT NULL COMMENT 'user/assistant',
  `type` varchar(16) NOT NULL DEFAULT 'text' COMMENT 'text/card',
  `content` mediumtext NULL,
  `payload_json` json NULL COMMENT '卡片等结构化内容',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_message_conversation` (`conversation_id`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能助手对话消息';
