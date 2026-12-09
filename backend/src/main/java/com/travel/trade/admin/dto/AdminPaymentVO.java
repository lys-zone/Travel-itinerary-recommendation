package com.travel.trade.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端支付单列表项。
 */
@Data
public class AdminPaymentVO {

    private String paymentNo;
    private String orderNo;
    private Long userId;
    private String userName;
    private String channel;
    private Long amountCent;
    private String status;
    private String thirdTradeNo;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
