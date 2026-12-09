-- ============================================================
-- 第四版支付链路增量迁移
-- 适用：已有 MySQL 数据卷的环境升级
-- 特性：可重复执行，不删除、不覆盖已有数据
-- 全新环境由 deploy/initdb/01_schema.sql.gz 自动建表
-- ============================================================

-- ---------- 商品 ----------

CREATE TABLE IF NOT EXISTS `product` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `type` varchar(16) NOT NULL COMMENT 'UNLOCK/TICKET/PACKAGE',
  `title` varchar(100) NOT NULL,
  `subtitle` varchar(200) DEFAULT NULL,
  `cover_url` varchar(512) DEFAULT NULL,
  `description` text,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 上架 0 下架',
  `sale_start` datetime DEFAULT NULL,
  `sale_end` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_type` (`status`,`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='支付商品';

CREATE TABLE IF NOT EXISTS `product_sku` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `product_id` bigint unsigned NOT NULL,
  `name` varchar(100) NOT NULL,
  `price_cent` bigint unsigned NOT NULL COMMENT '单价，分',
  `stock` int NOT NULL DEFAULT '0',
  `limit_per_user` int NOT NULL DEFAULT '1',
  `poi_id` bigint unsigned DEFAULT NULL COMMENT '关联 POI，可为空',
  `valid_days` int DEFAULT NULL COMMENT '有效天数，门票/套餐用',
  `status` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_poi` (`poi_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='商品 SKU';

-- ---------- 订单 ----------

CREATE TABLE IF NOT EXISTS `order_info` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `order_no` varchar(32) NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `total_amount_cent` bigint unsigned NOT NULL,
  `discount_amount_cent` bigint unsigned NOT NULL DEFAULT '0',
  `pay_amount_cent` bigint unsigned NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING_PAY',
  `client_token` varchar(64) DEFAULT NULL COMMENT '客户端幂等键',
  `pay_expire_at` datetime NOT NULL,
  `paid_at` datetime DEFAULT NULL,
  `completed_at` datetime DEFAULT NULL,
  `cancelled_at` datetime DEFAULT NULL,
  `close_reason` varchar(64) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  UNIQUE KEY `uk_user_client_token` (`user_id`,`client_token`),
  KEY `idx_user_status_time` (`user_id`,`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='订单主表';

CREATE TABLE IF NOT EXISTS `order_item` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `order_id` bigint unsigned NOT NULL,
  `product_id` bigint unsigned NOT NULL,
  `sku_id` bigint unsigned NOT NULL,
  `product_title` varchar(100) NOT NULL COMMENT '下单快照',
  `sku_name` varchar(100) NOT NULL COMMENT '下单快照',
  `poi_id` bigint unsigned DEFAULT NULL,
  `unit_price_cent` bigint unsigned NOT NULL,
  `quantity` int NOT NULL,
  `total_cent` bigint unsigned NOT NULL,
  `snapshot_json` json DEFAULT NULL COMMENT '商品快照',
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='订单明细';

CREATE TABLE IF NOT EXISTS `order_status_log` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `order_id` bigint unsigned NOT NULL,
  `from_status` varchar(24) DEFAULT NULL,
  `to_status` varchar(24) NOT NULL,
  `operator_type` varchar(16) NOT NULL COMMENT 'USER/SYSTEM/ADMIN/CHANNEL',
  `operator_id` bigint unsigned DEFAULT NULL,
  `remark` varchar(255) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order_time` (`order_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='订单状态流转日志';

-- ---------- 支付与退款 ----------

CREATE TABLE IF NOT EXISTS `payment_order` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `payment_no` varchar(32) NOT NULL,
  `order_id` bigint unsigned NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `channel` varchar(16) NOT NULL COMMENT '支付渠道，当前仅 MOCK',
  `amount_cent` bigint unsigned NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'INIT',
  `third_trade_no` varchar(64) DEFAULT NULL COMMENT '渠道流水号',
  `prepay_params` json DEFAULT NULL,
  `paid_at` datetime DEFAULT NULL,
  `closed_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_payment_no` (`payment_no`),
  UNIQUE KEY `uk_channel_trade` (`channel`,`third_trade_no`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='支付单';

CREATE TABLE IF NOT EXISTS `payment_callback_log` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `channel` varchar(16) NOT NULL,
  `payment_no` varchar(32) DEFAULT NULL,
  `third_trade_no` varchar(64) DEFAULT NULL,
  `raw_body` text,
  `signature` varchar(512) DEFAULT NULL,
  `verify_result` tinyint NOT NULL DEFAULT '0',
  `process_result` varchar(32) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_channel_trade` (`channel`,`third_trade_no`),
  KEY `idx_payment_no` (`payment_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='支付回调日志';

CREATE TABLE IF NOT EXISTS `refund_order` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `refund_no` varchar(32) NOT NULL,
  `order_id` bigint unsigned NOT NULL,
  `payment_id` bigint unsigned NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `amount_cent` bigint unsigned NOT NULL,
  `reason` varchar(255) DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'APPLIED',
  `third_refund_no` varchar(64) DEFAULT NULL,
  `refunded_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_no` (`refund_no`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='退款单';

CREATE TABLE IF NOT EXISTS `refund_callback_log` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `channel` varchar(16) NOT NULL,
  `refund_no` varchar(32) DEFAULT NULL,
  `third_refund_no` varchar(64) DEFAULT NULL,
  `raw_body` text,
  `signature` varchar(512) DEFAULT NULL,
  `verify_result` tinyint NOT NULL DEFAULT '0',
  `process_result` varchar(32) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_channel_refund` (`channel`,`third_refund_no`),
  KEY `idx_refund_no` (`refund_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='退款回调日志';

-- ---------- 履约（权益 / 核销码） ----------

CREATE TABLE IF NOT EXISTS `user_entitlement` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `entitlement_code` varchar(64) NOT NULL COMMENT '权益编码，如 ITINERARY_UNLOCK',
  `source_order_id` bigint unsigned NOT NULL COMMENT '来源订单',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 有效 0 已回收',
  `expire_at` datetime DEFAULT NULL,
  `revoked_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_code` (`user_id`,`entitlement_code`),
  KEY `idx_order` (`source_order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户虚拟权益';

CREATE TABLE IF NOT EXISTS `ticket_code` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `order_id` bigint unsigned NOT NULL,
  `order_item_id` bigint unsigned NOT NULL,
  `user_id` bigint unsigned NOT NULL,
  `code` varchar(32) NOT NULL COMMENT '核销码',
  `status` varchar(16) NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED/USED/REFUNDED',
  `expire_at` datetime DEFAULT NULL,
  `verified_at` datetime DEFAULT NULL,
  `verified_by` bigint unsigned DEFAULT NULL COMMENT '核销操作人',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`code`),
  KEY `idx_order` (`order_id`),
  KEY `idx_user_status` (`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='门票/套餐核销码';

-- ---------- 对账 ----------

CREATE TABLE IF NOT EXISTS `reconciliation_batch` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `bill_date` date NOT NULL,
  `channel` varchar(16) NOT NULL,
  `total_count` int NOT NULL DEFAULT '0',
  `total_amount_cent` bigint unsigned NOT NULL DEFAULT '0',
  `diff_count` int NOT NULL DEFAULT '0',
  `status` varchar(16) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/DONE/FAILED',
  `finished_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_date_channel` (`bill_date`,`channel`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对账批次';

CREATE TABLE IF NOT EXISTS `reconciliation_diff` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `batch_id` bigint unsigned NOT NULL,
  `payment_no` varchar(32) NOT NULL,
  `type` varchar(24) NOT NULL COMMENT 'LOCAL_ONLY/CHANNEL_ONLY/AMOUNT_MISMATCH/STATUS_MISMATCH',
  `local_amount_cent` bigint unsigned DEFAULT NULL,
  `channel_amount_cent` bigint unsigned DEFAULT NULL,
  `remark` varchar(255) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_batch` (`batch_id`),
  KEY `idx_payment_no` (`payment_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对账差异';
