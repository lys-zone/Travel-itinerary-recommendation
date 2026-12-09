package com.travel.mq;

/**
 * 退款成功事件。阶段 7 的通知与埋点消费。
 */
public record RefundSuccessMessage(String refundNo,
                                   String orderNo,
                                   Long orderId,
                                   Long userId,
                                   Long amountCent) {
}
