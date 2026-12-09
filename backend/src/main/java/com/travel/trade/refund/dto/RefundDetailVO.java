package com.travel.trade.refund.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 退款详情。
 */
@Data
public class RefundDetailVO {

    private String refundNo;
    private String orderNo;
    private Long amountCent;
    private String reason;
    private String status;
    private String thirdRefundNo;
    private LocalDateTime refundedAt;
    private LocalDateTime createdAt;
}
