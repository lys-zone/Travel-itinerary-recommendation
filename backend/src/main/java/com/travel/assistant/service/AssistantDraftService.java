package com.travel.assistant.service;

import com.travel.assistant.dto.AssistantDraftResult;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import com.travel.itinerary.dto.ItineraryPlanRequest;
import com.travel.itinerary.dto.ItineraryVO;
import com.travel.itinerary.service.ItineraryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 一句话直出草稿：理解结果直接映射为规划参数，缺的信息用默认值补齐并明确告知。
 * 草稿走完整优化后再展示，确认保存即保存这一版。
 */
@Service
@RequiredArgsConstructor
public class AssistantDraftService {

    private static final int DEFAULT_DAYS = 2;

    private final IntentParser intentParser;
    private final ItineraryService itineraryService;

    public AssistantDraftResult draft(Long userId, IntentParseRequest request) {
        IntentResult intent = intentParser.parse(request);
        return build(userId, request, intent);
    }

    /** SSE 分步返回：先推理解结果（intent），再推草稿（draft）；失败推 error 后结束。 */
    public void draftStream(Long userId, IntentParseRequest request, SseEmitter emitter) {
        try {
            IntentResult intent = intentParser.parse(request);
            safeSend(emitter, "intent", intent);
            safeSend(emitter, "draft", build(userId, request, intent));
        } catch (Exception e) {
            safeSend(emitter, "error", Map.of(
                    "message", e.getMessage() == null ? "草稿生成失败，请稍后重试" : e.getMessage()));
        } finally {
            emitter.complete();
        }
    }

    private AssistantDraftResult build(Long userId, IntentParseRequest request, IntentResult intent) {
        List<String> assumptions = new ArrayList<>();
        AssistantDraftResult result = new AssistantDraftResult();
        result.setIntent(intent);
        result.setAssumptions(assumptions);
        boolean outOfScope = intent.getWarnings() != null
                && intent.getWarnings().stream().anyMatch(w -> w.contains("暂不支持"));
        if (outOfScope) {
            return result;
        }
        result.setDraft(itineraryService.plan(userId, toPlanRequest(intent, request, assumptions)));
        return result;
    }

    private static void safeSend(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (Exception ignored) {
            // 客户端已断开，忽略发送失败
        }
    }

    private ItineraryPlanRequest toPlanRequest(IntentResult intent, IntentParseRequest request,
                                               List<String> assumptions) {
        IntentSlots slots = intent.getSlots();
        ItineraryPlanRequest plan = new ItineraryPlanRequest();
        if (slots.getDays() == null) {
            plan.setDays(DEFAULT_DAYS);
            assumptions.add("没说玩几天，先按 2 天排");
        } else {
            plan.setDays(slots.getDays());
        }
        plan.setNights(slots.getNights());
        plan.setPace(slots.getPace());
        plan.setCompanion(slots.getCompanion());
        plan.setInterests(slots.getInterests().isEmpty() ? null : slots.getInterests());
        plan.setPreferredTags(slots.getPreferredTags());
        plan.setAvoidTags(slots.getAvoidTags());
        plan.setStrictTagFilter(!slots.getPreferredTags().isEmpty());
        plan.setLodgingPreference(slots.getLodgingPreference());
        if ("per_person".equals(slots.getBudgetScope()) && slots.getBudgetAmount() != null) {
            assumptions.add("人均预算 ¥" + slots.getBudgetAmount().stripTrailingZeros().toPlainString()
                    + "，先不设总预算上限");
        } else {
            plan.setBudgetAmount(slots.getBudgetAmount());
            plan.setBudgetLevel(slots.getBudgetLevel());
        }
        if (slots.getStartDate() == null) {
            plan.setStartDate(LocalDate.now().plusDays(1));
            assumptions.add("没说出发日期，先按明天出发");
        } else {
            plan.setStartDate(slots.getStartDate());
        }
        plan.setStartLng(request.getLng());
        plan.setStartLat(request.getLat());
        plan.setUseAlns(true);
        // 助手草稿直接落库（status=generated/draft），后续「换景点/放松某天/锁定」可直接就地编辑
        plan.setPreview(false);
        return plan;
    }
}
