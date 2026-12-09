-- V4-08 智能助手解析日志（可重复执行；不保存原始文本）
CREATE TABLE IF NOT EXISTS `assistant_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NULL COMMENT '登录用户 ID；游客为空',
  `anonymous_id` char(64) NULL COMMENT '访客 IP + UA 的 SHA-256',
  `text_hash` char(64) NOT NULL COMMENT '原始需求文本的 SHA-256',
  `source` varchar(16) NOT NULL COMMENT 'rule/llm',
  `slots_json` json NOT NULL COMMENT '结构化槽位',
  `missing_json` json NOT NULL COMMENT '缺失字段',
  `warnings_json` json NOT NULL COMMENT '解析警告',
  `confidence` decimal(5,4) NOT NULL,
  `latency_ms` int NOT NULL,
  `correct` tinyint NULL COMMENT 'NULL 未反馈；1 正确；0 错误',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_assistant_log_created` (`created_at`),
  KEY `idx_assistant_log_source` (`source`),
  KEY `idx_assistant_log_feedback` (`correct`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='智能助手解析评测日志';
