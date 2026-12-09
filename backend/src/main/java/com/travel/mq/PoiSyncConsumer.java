package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import com.travel.search.PoiIndexSyncService;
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
 * POI 索引同步消费者。当前 POI 没有管理端写入口，事件链路为后续管理端预留；
 * 平时由启动全量同步兜底，消费逻辑与帖子一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PoiSyncConsumer {

    private static final TypeReference<MqMessage<PostSyncMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final PoiIndexSyncService poiIndexSyncService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.poiSync}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<PostSyncMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            PostSyncMessage payload = envelope.getPayload();
            if (payload != null && payload.postId() != null) {
                if (payload.isDelete()) {
                    poiIndexSyncService.delete(payload.postId());
                } else {
                    poiIndexSyncService.syncOne(payload.postId());
                }
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getPoiSync(), e);
        }
    }
}
