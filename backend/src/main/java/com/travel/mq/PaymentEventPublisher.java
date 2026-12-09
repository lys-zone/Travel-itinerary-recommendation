package com.travel.mq;

import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 支付事件入口，投递失败只记录日志，支付状态已落库。
 */
@Component
@RequiredArgsConstructor
public class PaymentEventPublisher {

    private static final String TYPE_PAYMENT_SUCCESS = "payment.success";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publishSuccess(PaymentSuccessMessage message) {
        return mqPublisher.publish(properties.getQueues().getPaymentSuccess(),
                MqMessage.of(TYPE_PAYMENT_SUCCESS, message));
    }
}
