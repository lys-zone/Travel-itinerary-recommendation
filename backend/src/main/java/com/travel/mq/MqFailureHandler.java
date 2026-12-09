package com.travel.mq;

import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 消费失败兜底：手动 ack 模式下由消费者显式调用。
 * <p>
 * 重投次数记在 x-retry-count 头里，达到上限后 nack 且不重回队列，
 * 由队列参数 x-dead-letter-exchange 转入 travel.dlq。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MqFailureHandler {

    public static final String RETRY_HEADER = "x-retry-count";
    private static final int MAX_RETRY = 3;

    private final RabbitTemplate rabbitTemplate;
    private final MqProperties properties;

    public void handle(Message message, Channel channel, long deliveryTag,
                       String routingKey, Exception cause) throws IOException {
        int retried = retryCount(message);
        try {
            if (retried < MAX_RETRY) {
                Message retry = MessageBuilder.fromMessage(message)
                        .setHeader(RETRY_HEADER, retried + 1)
                        .build();
                rabbitTemplate.send(properties.getExchange(), routingKey, retry);
                channel.basicAck(deliveryTag, false);
                log.warn("消息处理失败，第 {}/{} 次重投：routingKey={}, error={}",
                        retried + 1, MAX_RETRY, routingKey, cause.getMessage());
                return;
            }
        } catch (Exception e) {
            log.warn("失败消息重投异常，直接进死信：{}", e.getMessage());
        }
        channel.basicNack(deliveryTag, false, false);
        log.error("消息重试 {} 次仍失败，进入死信：routingKey={}, error={}",
                MAX_RETRY, routingKey, cause.getMessage());
    }

    private static int retryCount(Message message) {
        Object value = message.getMessageProperties().getHeaders().get(RETRY_HEADER);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return 0;
    }
}
