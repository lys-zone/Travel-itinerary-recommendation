package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.behavior.service.InteractionService;
import com.travel.config.MqProperties;
import com.travel.rec.service.FeatureRefreshTrigger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

/**
 * 行为埋点消费者：一次消息对应一次批量 insert，eventId 唯一索引保证重复消费不重复入库。
 * <p>
 * 手动 ack：成功即 ack；失败按 {@link MqFailureHandler} 重投，超过上限进死信。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BehaviorEventConsumer {

    private static final TypeReference<MqMessage<List<BehaviorEventMessage>>> TYPE =
            new TypeReference<>() {
            };

    private final ObjectMapper objectMapper;
    private final InteractionService interactionService;
    private final FeatureRefreshTrigger featureRefreshTrigger;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.behavior}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<List<BehaviorEventMessage>> envelope =
                    objectMapper.readValue(message.getBody(), TYPE);
            List<BehaviorEventMessage> events = envelope.getPayload();
            interactionService.saveBatch(events);
            // 交易类行为影响推荐权重，去抖触发一次算法特征刷新
            boolean tradeEvent = events.stream().anyMatch(event ->
                    "pay_success".equals(event.getType()) || "refund".equals(event.getType()));
            if (tradeEvent) {
                featureRefreshTrigger.requestRefresh();
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getBehavior(), e);
        }
    }
}
