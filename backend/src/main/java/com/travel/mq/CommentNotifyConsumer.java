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
 * 评论通知消费者：写入 notification 表，按评论 ID 去重，重复消费不产生重复通知。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CommentNotifyConsumer {

    private static final TypeReference<MqMessage<CommentNotifyMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.notifyComment}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<CommentNotifyMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            CommentNotifyMessage payload = envelope.getPayload();
            if (payload != null) {
                notificationService.save(payload.commentId(), payload.receiverId(),
                        payload.actorId(), payload.content());
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getNotifyComment(), e);
        }
    }
}
