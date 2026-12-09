package com.travel.mq;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * 统一消息信封。
 * <p>
 * eventId 用于消费端幂等，type 用于区分业务事件，payload 保持业务无关。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MqMessage<T> {

    private String eventId;
    private String type;
    private Instant occurredAt;
    private T payload;

    public static <T> MqMessage<T> of(String type, T payload) {
        return new MqMessage<>(UUID.randomUUID().toString(), type, Instant.now(), payload);
    }
}
