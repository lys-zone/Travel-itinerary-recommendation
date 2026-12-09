package com.travel.mq;

/**
 * 支付/退款站内通知事件。
 *
 * @param type       PAYMENT / REFUND
 * @param targetType 关联对象类型，固定 ORDER
 */
public record PaymentNotifyMessage(Long userId,
                                   String type,
                                   String targetType,
                                   Long targetId,
                                   String content) {
}
