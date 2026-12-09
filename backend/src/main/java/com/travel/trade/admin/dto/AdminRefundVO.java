package com.travel.trade.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端退款单列表项。
 */
@Data
public class AdminRefundVO {

    private String refundNo;
    private String orderNo;
    private Long userId;
    private String userName;
    private Long amountCent;
    private String reason;
    private String status;
    private String thirdRefundNo;
    private LocalDateTime refundedAt;
    private LocalDateTime createdAt;
}
