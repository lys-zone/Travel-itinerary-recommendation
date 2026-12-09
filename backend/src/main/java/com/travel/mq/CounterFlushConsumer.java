package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.community.mapper.PostMapper;
import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;

/**
 * 计数刷库消费者：把消息里的点赞/评论增量写回 post 表。
 * 用信封 eventId 在 Redis 做 24 小时幂等去重，重投不会重复计数。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CounterFlushConsumer {

    private static final TypeReference<MqMessage<CounterFlushMessage>> TYPE = new TypeReference<>() {
    };
    private static final String DEDUPE_KEY = "counter:evt:";

    private final ObjectMapper objectMapper;
    private final PostMapper postMapper;
    private final StringRedisTemplate redisTemplate;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.counterFlush}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<CounterFlushMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            CounterFlushMessage payload = envelope.getPayload();
            if (payload != null && payload.postId() != null && envelope.getEventId() != null) {
                Boolean first = redisTemplate.opsForValue()
                        .setIfAbsent(DEDUPE_KEY + envelope.getEventId(), "1", Duration.ofDays(1));
                if (Boolean.FALSE.equals(first)) {
                    log.debug("计数事件已处理，跳过：eventId={}", envelope.getEventId());
                } else {
                    if (payload.likeDelta() != 0) {
                        postMapper.adjustLikeCount(payload.postId(), payload.likeDelta());
                    }
                    if (payload.commentDelta() != 0) {
                        postMapper.adjustCommentCount(payload.postId(), payload.commentDelta());
                    }
                }
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getCounterFlush(), e);
        }
    }
}
