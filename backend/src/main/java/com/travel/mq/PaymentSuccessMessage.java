package com.travel.mq;

/**
 * 支付成功事件。履约、通知与埋点在后续阶段消费。
 */
public record PaymentSuccessMessage(String orderNo,
                                    String paymentNo,
                                    Long orderId,
                                    Long userId,
                                    Long amountCent) {
}
