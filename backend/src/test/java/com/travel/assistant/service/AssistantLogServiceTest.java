package com.travel.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.dto.AssistantLogStats;
import com.travel.assistant.dto.AssistantSourceCount;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import com.travel.assistant.mapper.AssistantLogMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AssistantLogServiceTest {

    @Test
    void loggingFailureDoesNotBreakParseResult() {
        AssistantLogMapper mapper = proxy((method, args) -> {
            throw new IllegalStateException("database unavailable");
        });
        AssistantLogService service = new AssistantLogService(mapper, new ObjectMapper());
        IntentParseRequest request = new IntentParseRequest();
        request.setText("杭州两天一晚");
        IntentResult result = new IntentResult();
        result.setSlots(new IntentSlots());
        result.setSource("rule");
        assertDoesNotThrow(() -> service.record(request, result, null, "127.0.0.1|test", 12));
    }

    @Test
    void accuracyOnlyUsesReviewedSamples() {
        AssistantLogStats stats = new AssistantLogStats();
        stats.setTotal(20);
        stats.setReviewed(4);
        stats.setCorrect(3);
        AssistantSourceCount source = new AssistantSourceCount();
        source.setSource("rule");
        source.setTotal(20);
        AssistantLogMapper mapper = proxy((name, args) -> name.equals("selectStats") ? stats : List.of(source));
        AssistantLogStats result = new AssistantLogService(mapper, new ObjectMapper()).stats(7);
        assertEquals(75.0, result.getAccuracy());
        assertEquals(20L, result.getSourceCounts().get("rule"));
    }

    @Test
    void accuracyIsNullWithoutFeedback() {
        AssistantLogStats stats = new AssistantLogStats();
        AssistantLogMapper mapper = proxy((name, args) -> name.equals("selectStats") ? stats : List.of());
        AssistantLogStats result = new AssistantLogService(mapper, new ObjectMapper()).stats(7);
        assertEquals(null, result.getAccuracy());
    }

    private AssistantLogMapper proxy(java.util.function.BiFunction<String, Object[], Object> handler) {
        return (AssistantLogMapper) Proxy.newProxyInstance(AssistantLogMapper.class.getClassLoader(),
                new Class<?>[]{AssistantLogMapper.class}, (proxy, method, args) -> handler.apply(method.getName(), args));
    }
}
