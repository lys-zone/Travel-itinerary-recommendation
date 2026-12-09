package com.travel.mq;

import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 支付/退款通知投递入口，失败只记录日志，业务状态已落库。
 */
@Component
@RequiredArgsConstructor
public class PaymentNotifyPublisher {

    private static final String TYPE_NOTIFY_PAYMENT = "notify.payment";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publish(PaymentNotifyMessage message) {
        return mqPublisher.publish(properties.getQueues().getNotifyPayment(),
                MqMessage.of(TYPE_NOTIFY_PAYMENT, message));
    }
}
