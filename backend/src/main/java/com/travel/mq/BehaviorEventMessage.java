package com.travel.mq;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 行为埋点 MQ 消息体。
 * <p>
 * eventId 是消费端幂等键，对应 interaction.event_id 唯一索引；
 * 消费端批量写库，批量曝光一次只产生一条消息、一次 insert。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BehaviorEventMessage {

    private String eventId;
    private Long userId;
    private Long poiId;
    private String type;
    private BigDecimal score;
    private String requestId;
    private Map<String, Object> context;
    private LocalDateTime ts;
}
