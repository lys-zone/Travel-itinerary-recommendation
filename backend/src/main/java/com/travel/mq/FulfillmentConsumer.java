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
 * 支付成功履约消费者。
 * <p>
 * 履约服务内部通过订单状态条件更新与权益/核销码唯一键保证幂等，
 * 重复消息或并发消费不会重复发放。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FulfillmentConsumer {

    private static final TypeReference<MqMessage<PaymentSuccessMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final FulfillmentService fulfillmentService;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.paymentSuccess}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<PaymentSuccessMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            PaymentSuccessMessage payload = envelope.getPayload();
            if (payload != null && payload.orderId() != null) {
                fulfillmentService.fulfill(payload);
                log.info("支付成功履约消息处理完成：orderNo={}", payload.orderNo());
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getPaymentSuccess(), e);
        }
    }
}
