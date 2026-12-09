package com.travel.trade.order.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class OrderDetailVO {

    /** 订单主键，晒单等关联场景使用 */
    private Long id;
    private String orderNo;
    private String status;
    private Long totalAmountCent;
    private Long discountAmountCent;
    private Long payAmountCent;
    private LocalDateTime payExpireAt;
    private LocalDateTime paidAt;
    private LocalDateTime completedAt;
    private LocalDateTime cancelledAt;
    private String closeReason;
    private LocalDateTime createdAt;
    private List<OrderItemVO> items;
    private List<OrderStatusLogVO> logs;
}
