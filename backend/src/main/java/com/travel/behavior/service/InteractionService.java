package com.travel.behavior.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.behavior.entity.Interaction;
import com.travel.behavior.mapper.InteractionMapper;
import com.travel.mq.BehaviorEventMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 行为埋点写入。所有事件追加到 interaction 表，供推荐模型训练与效果分析使用。
 * <p>
 * HTTP 埋点由 {@link com.travel.mq.BehaviorEventPublisher} 投递 MQ，消费端批量写库；
 * MQ 不可用时回落本服务的异步批量写入。收藏/评分等业务写入仍保持同步，
 * 避免与业务事务的提交顺序产生歧义。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InteractionService {

    private final InteractionMapper interactionMapper;
    private final ObjectMapper objectMapper;

    /** 批量写入：INSERT IGNORE，eventId 重复的事件自动跳过，消费重投天然幂等 */
    public void saveBatch(List<BehaviorEventMessage> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        List<Interaction> rows = new ArrayList<>(events.size());
        for (BehaviorEventMessage event : events) {
            Interaction row = new Interaction();
            row.setEventId(event.getEventId());
            row.setUserId(event.getUserId());
            row.setPoiId(event.getPoiId());
            row.setType(event.getType());
            row.setScore(event.getScore());
            row.setRequestId(event.getRequestId());
            row.setTs(event.getTs());
            if (event.getContext() != null && !event.getContext().isEmpty()) {
                try {
                    row.setContextJson(objectMapper.writeValueAsString(event.getContext()));
                } catch (JsonProcessingException e) {
                    log.warn("行为上下文序列化失败，已忽略: {}", e.getMessage());
                }
            }
            rows.add(row);
        }
        interactionMapper.insertBatch(rows);
    }

    /** MQ 不可用时的回落路径：异步批量写入，不阻塞上报请求 */
    @Async
    public void saveBatchAsync(List<BehaviorEventMessage> events) {
        try {
            saveBatch(events);
        } catch (Exception e) {
            log.warn("行为埋点回落写入失败，已忽略：{}", e.getMessage());
        }
    }

    public void record(Long userId, Long poiId, String type, BigDecimal score,
                       String requestId, Map<String, Object> context) {
        Interaction event = new Interaction();
        event.setUserId(userId);
        event.setPoiId(poiId);
        event.setType(type);
        event.setScore(score);
        event.setRequestId(requestId);
        if (context != null && !context.isEmpty()) {
            try {
                event.setContextJson(objectMapper.writeValueAsString(context));
            } catch (JsonProcessingException e) {
                log.warn("行为上下文序列化失败，已忽略: {}", e.getMessage());
            }
        }
        interactionMapper.insert(event);
    }
}
