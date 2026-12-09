package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import com.travel.search.PostIndexSyncService;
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
 * 帖子索引同步消费者：UPSERT 重新查库写入 ES，DELETE 直接删除文档。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PostSyncConsumer {

    private static final TypeReference<MqMessage<PostSyncMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final PostIndexSyncService postIndexSyncService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.postSync}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<PostSyncMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            PostSyncMessage payload = envelope.getPayload();
            if (payload != null && payload.postId() != null) {
                if (payload.isDelete()) {
                    postIndexSyncService.delete(payload.postId());
                } else {
                    postIndexSyncService.syncOne(payload.postId());
                }
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getPostSync(), e);
        }
    }
}
