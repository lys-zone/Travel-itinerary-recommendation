package com.travel.trade.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单主表。状态流转见 docs/支付链路设计.md。
 */
@Data
@TableName("order_info")
public class OrderInfo {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String orderNo;
    private Long userId;
    private Long totalAmountCent;
    private Long discountAmountCent;
    private Long payAmountCent;
    private String status;
    private String clientToken;
    private LocalDateTime payExpireAt;
    private LocalDateTime paidAt;
    private LocalDateTime completedAt;
    private LocalDateTime cancelledAt;
    private String closeReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
