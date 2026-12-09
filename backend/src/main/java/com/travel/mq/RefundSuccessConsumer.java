package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import com.travel.trade.fulfillment.service.FulfillmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 退款成功消费：幂等回收权益、作废核销码，作为退款事务内同步回收的兜底。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RefundSuccessConsumer {

    private static final TypeReference<MqMessage<RefundSuccessMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final FulfillmentService fulfillmentService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.refundSuccess}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<RefundSuccessMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            RefundSuccessMessage payload = envelope.getPayload();
            if (payload != null && payload.orderId() != null) {
                fulfillmentService.revokeByOrder(payload.orderId());
                log.info("退款成功消息处理完成：refundNo={}, orderNo={}",
                        payload.refundNo(), payload.orderNo());
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getRefundSuccess(), e);
        }
    }
}
