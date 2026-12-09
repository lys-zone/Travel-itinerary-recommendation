package com.travel.assistant.service;

import com.travel.assistant.dto.AssistantLogStats;
import com.travel.assistant.dto.AssistantSourceCount;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.entity.AssistantLog;
import com.travel.assistant.mapper.AssistantLogMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 解析日志异步落库；评测失败绝不能影响用户已经拿到的解析结果。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantLogService {

    private final AssistantLogMapper assistantLogMapper;
    private final ObjectMapper objectMapper;

    @Async
    public void record(IntentParseRequest request, IntentResult result, Long userId,
                       String anonymousKey, int latencyMs) {
        try {
            AssistantLog log = new AssistantLog();
            log.setUserId(userId);
            log.setAnonymousId(userId == null ? sha256(anonymousKey == null ? "unknown" : anonymousKey) : null);
            log.setTextHash(sha256(normalizeForHash(request.getText())));
            log.setSource(result.getSource());
            log.setSlotsJson(objectMapper.writeValueAsString(result.getSlots()));
            log.setMissingJson(objectMapper.writeValueAsString(result.getMissing()));
            log.setWarningsJson(objectMapper.writeValueAsString(result.getWarnings()));
            log.setConfidence(result.getConfidence());
            log.setLatencyMs(latencyMs);
            assistantLogMapper.insert(log);
        } catch (Exception error) {
            log.warn("智能助手解析日志写入失败，不影响解析结果", error);
        }
    }

    public AssistantLogStats stats(int days) {
        AssistantLogStats stats = assistantLogMapper.selectStats(days);
        stats.setDays(days);
        for (AssistantSourceCount source : assistantLogMapper.countBySource(days)) {
            stats.getSourceCounts().put(source.getSource(), source.getTotal());
        }
        if (stats.getReviewed() > 0) {
            stats.setAccuracy(Math.round((double) stats.getCorrect() / stats.getReviewed() * 10000.0) / 100.0);
        }
        return stats;
    }

    public void feedback(Long id, boolean correct) {
        AssistantLog log = assistantLogMapper.selectById(id);
        if (log == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "解析日志不存在");
        }
        AssistantLog patch = new AssistantLog();
        patch.setId(id);
        patch.setCorrect(correct ? 1 : 0);
        assistantLogMapper.updateById(patch);
    }

    private static String normalizeForHash(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
