package com.travel.mq;

import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 退款事件入口，投递失败只记录日志，退款状态已落库。
 */
@Component
@RequiredArgsConstructor
public class RefundEventPublisher {

    private static final String TYPE_REFUND_SUCCESS = "refund.success";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publishSuccess(RefundSuccessMessage message) {
        return mqPublisher.publish(properties.getQueues().getRefundSuccess(),
                MqMessage.of(TYPE_REFUND_SUCCESS, message));
    }
}
