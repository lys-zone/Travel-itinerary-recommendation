package com.travel.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.travel.config.MqProperties;
import com.travel.rec.entity.RecLog;
import com.travel.rec.mapper.RecLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 推荐日志消费者。
 * <p>
 * rec_log.request_id 已有唯一索引，重复消费命中唯一键时直接 ack 忽略；
 * 其他异常按统一策略重投，超限进死信。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.mq", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RecLogConsumer {

    private static final TypeReference<MqMessage<RecLogMessage>> TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final RecLogMapper recLogMapper;
    private final MqFailureHandler failureHandler;
    private final MqProperties properties;

    @RabbitListener(queues = "#{mqProperties.queues.recLog}")
    public void onMessage(Message message, Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        try {
            MqMessage<RecLogMessage> envelope = objectMapper.readValue(message.getBody(), TYPE);
            RecLogMessage payload = envelope.getPayload();
            if (payload != null) {
                try {
                    recLogMapper.insert(toEntity(payload));
                } catch (DuplicateKeyException e) {
                    log.debug("推荐日志已存在，跳过：requestId={}", payload.getRequestId());
                }
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            failureHandler.handle(message, channel, deliveryTag,
                    properties.getQueues().getRecLog(), e);
        }
    }

    private static RecLog toEntity(RecLogMessage payload) {
        RecLog recLog = new RecLog();
        recLog.setRequestId(payload.getRequestId());
        recLog.setUserId(payload.getUserId());
        recLog.setScene(payload.getScene());
        recLog.setCandidatesJson(payload.getCandidatesJson());
        recLog.setChosenJson(payload.getChosenJson());
        recLog.setModelVersion(payload.getModelVersion());
        recLog.setContextJson(payload.getContextJson());
        return recLog;
    }
}
