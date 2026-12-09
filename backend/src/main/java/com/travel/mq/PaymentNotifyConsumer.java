package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.community.service.NotificationService;
import com.travel.config.MqProperties;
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
 * 支付/退款通知消费者：写入站内通知，按接收人 + 类型 + 关联对象去重。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PaymentNotifyConsumer {

    private static final TypeReference<MqMessage<PaymentNotifyMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.notifyPayment}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<PaymentNotifyMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            PaymentNotifyMessage payload = envelope.getPayload();
            if (payload != null && payload.userId() != null && payload.targetId() != null) {
                notificationService.saveOnce(payload.userId(), payload.type(),
                        payload.targetType(), payload.targetId(), payload.content());
                log.info("支付通知写入完成：userId={}, type={}, targetId={}",
                        payload.userId(), payload.type(), payload.targetId());
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getNotifyPayment(), e);
        }
    }
}
