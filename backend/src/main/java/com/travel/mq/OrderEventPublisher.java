package com.travel.mq;

import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 支付订单事件入口。
 * <p>
 * 返回 false 表示 MQ 不可用；订单仍已落库，由阶段 4 的定时扫描兜底关单。
 */
@Component
@RequiredArgsConstructor
public class OrderEventPublisher {

    private static final String TYPE_ORDER_TIMEOUT = "order.timeout";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publishTimeout(String orderNo, long delayMs) {
        return mqPublisher.publish(properties.getQueues().getOrderDelay(),
                MqMessage.of(TYPE_ORDER_TIMEOUT, new OrderTimeoutMessage(orderNo)), delayMs);
    }
}
