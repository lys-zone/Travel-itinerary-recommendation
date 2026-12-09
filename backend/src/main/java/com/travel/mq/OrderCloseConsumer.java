package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import com.travel.trade.order.service.OrderService;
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
 * 订单超时关单消费者。
 * <p>
 * order.delay.queue 中的消息过期后死信到 order.close.queue；
 * 关闭逻辑带状态条件更新，重复消息不会重复释放库存。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCloseConsumer {

    private static final TypeReference<MqMessage<OrderTimeoutMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final OrderService orderService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.orderClose}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<OrderTimeoutMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            OrderTimeoutMessage payload = envelope.getPayload();
            if (payload != null && payload.orderNo() != null) {
                boolean closed = orderService.closeTimeoutOrder(payload.orderNo());
                log.info("超时关单消息处理完成：orderNo={}, closed={}", payload.orderNo(), closed);
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getOrderClose(), e);
        }
    }
}
