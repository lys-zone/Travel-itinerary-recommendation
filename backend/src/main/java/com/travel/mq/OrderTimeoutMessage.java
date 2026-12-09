package com.travel.mq;

/**
 * 订单超时消息。延迟队列到期后由关单消费者处理。
 */
public record OrderTimeoutMessage(String orderNo) {
}
