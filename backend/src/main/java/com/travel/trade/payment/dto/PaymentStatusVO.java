package com.travel.trade.payment.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class PaymentStatusVO {

    private String paymentNo;
    private String orderNo;
    private String channel;
    private Long amountCent;
    private String status;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
