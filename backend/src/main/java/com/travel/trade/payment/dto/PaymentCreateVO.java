package com.travel.trade.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@AllArgsConstructor
public class PaymentCreateVO {

    private String paymentNo;
    private String orderNo;
    private String channel;
    /** 支付金额，单位分 */
    private Long amountCent;
    private String status;
    private Map<String, Object> prepayParams;
    private LocalDateTime payExpireAt;
}
