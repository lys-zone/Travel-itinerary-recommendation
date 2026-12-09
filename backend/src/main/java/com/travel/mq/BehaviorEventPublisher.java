package com.travel.mq;

import com.travel.behavior.dto.BehaviorEventRequest;
import com.travel.behavior.service.InteractionService;
import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 行为埋点投递入口。
 * <p>
 * 一次 HTTP 上报（单条或最多 50 条批量）只产生一条 MQ 消息，消费端批量写库；
 * MQ 不可用时回落 {@link InteractionService#saveBatchAsync}，接口始终 200。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BehaviorEventPublisher {

    private static final String EVENT_TYPE = "behavior.batch";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;
    private final InteractionService interactionService;

    public void publish(BehaviorEventRequest request, Long userId) {
        publishAll(List.of(request), userId);
    }

    public void publishAll(List<BehaviorEventRequest> requests, Long userId) {
        if (requests == null || requests.isEmpty()) {
            return;
        }
        List<BehaviorEventMessage> events = requests.stream()
                .map(request -> toMessage(request, userId))
                .toList();
        boolean sent = mqPublisher.publish(properties.getQueues().getBehavior(),
                MqMessage.of(EVENT_TYPE, events));
        if (!sent) {
            log.debug("行为埋点 MQ 不可用，回落异步写库：size={}", events.size());
            interactionService.saveBatchAsync(events);
        }
    }

    private static BehaviorEventMessage toMessage(BehaviorEventRequest request, Long userId) {
        return new BehaviorEventMessage(
                UUID.randomUUID().toString(),
                userId,
                request.getPoiId(),
                request.getType(),
                request.getScore(),
                request.getRequestId(),
                request.getContext(),
                LocalDateTime.now());
    }
}
