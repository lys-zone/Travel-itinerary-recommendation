package com.travel.trade.payment.event;

/**
 * Mock 支付单创建事件，用于配置开启自动支付成功时在事务提交后模拟渠道回调。
 */
public record MockPaymentCreatedEvent(String paymentNo) {
}
