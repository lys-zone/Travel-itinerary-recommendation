package com.travel.trade.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户虚拟权益（付费解锁类商品）。
 * <p>
 * 同一用户同一权益只保留一行，(user_id, entitlement_code) 唯一；
 * 重复消费支付成功消息时按幂等更新处理。
 */
@Data
@TableName("user_entitlement")
public class UserEntitlement {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    /** 权益编码，由商品维度生成，如 UNLOCK_4 */
    private String entitlementCode;
    private Long sourceOrderId;
    /** 1 有效 0 已回收 */
    private Integer status;
    private LocalDateTime expireAt;
    private LocalDateTime revokedAt;
    private LocalDateTime createdAt;
}
