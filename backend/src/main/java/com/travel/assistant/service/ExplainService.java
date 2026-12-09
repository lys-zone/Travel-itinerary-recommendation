package com.travel.assistant.service;

import com.travel.assistant.dto.ExplainRequest;
import com.travel.assistant.dto.ExplainResult;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.service.ItineraryService;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 模板讲解：所有数字直接取行程详情，不调用模型、不新增景点事实 */
@Service
public class ExplainService {

    private final ItineraryService itineraryService;

    public ExplainService(ItineraryService itineraryService) {
        this.itineraryService = itineraryService;
    }

    public ExplainResult explain(Long userId, ExplainRequest request) {
        // detail 内部统一校验归属，讲解不能绕过行程读取权限
        ItineraryDetailVO detail = itineraryService.detail(userId, request.getItineraryId());
        return explainDetail(detail, request.getDay());
    }

    /** 预览讲解：数据来自 Redis 中的预览快照，不落库、不改变保存流程 */
    public ExplainResult explainPreview(Long userId, String previewId, Integer day) {
        ItineraryDetailVO detail = itineraryService.previewDetail(userId, previewId);
        return explainDetail(detail, day);
    }

    private ExplainResult explainDetail(ItineraryDetailVO detail, Integer day) {
        ExplainResult result = new ExplainResult();
        result.setOverview(overview(detail));
        List<ItineraryDayVO> sourceDays = detail.getDays() == null ? List.of() : detail.getDays();
        for (ItineraryDayVO sourceDay : sourceDays) {
            if (day != null && !day.equals(sourceDay.getDayIndex())) continue;
            result.getDays().add(dayExplanation(sourceDay));
        }
        result.setTradeoffs(tradeoffs(detail));
        return result;
    }

    /**
     * SSE 分段推送：先概览，再逐天，再取舍说明。
     * 数据与一次性 explain 完全一致，仅改变到达节奏；出错时前端会退回一次性接口。
     */
    @Async
    public void streamExplain(Long userId, ExplainRequest request, SseEmitter emitter) {
        streamResult(() -> explain(userId, request), emitter);
    }

    /** 预览版 SSE：与已保存行程使用同一套讲解模板 */
    @Async
    public void streamPreviewExplain(Long userId, String previewId, SseEmitter emitter) {
        streamResult(() -> explainPreview(userId, previewId, null), emitter);
    }

    private void streamResult(java.util.function.Supplier<ExplainResult> supplier, SseEmitter emitter) {
        try {
            ExplainResult result = supplier.get();
            emitter.send(SseEmitter.event().name("overview").data(Map.of("overview", result.getOverview())));
            for (ExplainResult.DayExplanation day : result.getDays()) {
                emitter.send(SseEmitter.event().name("day").data(day));
            }
            for (String tradeoff : result.getTradeoffs()) {
                emitter.send(SseEmitter.event().name("tradeoff").data(Map.of("text", tradeoff)));
            }
            emitter.send(SseEmitter.event().name("done").data(Map.of("days", result.getDays().size())));
            emitter.complete();
        } catch (Exception e) {
            emitter.completeWithError(e);
        }
    }

    private String overview(ItineraryDetailVO detail) {
        int dayCount = detail.getDayCount() == null ? 0 : detail.getDayCount();
        return String.format("本行程共 %d 天，预估花费 %s 元，交通合计 %d 分钟、%s。讲解仅使用行程中已有的排程与费用数据。",
                dayCount, money(detail.getTotalCost()), detail.getTotalTravelMinutes() == null ? 0 : detail.getTotalTravelMinutes(),
                distance(detail.getTotalDistanceM()));
    }

    private ExplainResult.DayExplanation dayExplanation(ItineraryDayVO day) {
        ExplainResult.DayExplanation explanation = new ExplainResult.DayExplanation();
        explanation.setDay(day.getDayIndex());
        List<ItineraryItemVO> items = day.getItems() == null ? List.of() : day.getItems();
        List<String> names = items.stream().map(ItineraryItemVO::getPoiName).filter(name -> name != null && !name.isBlank()).toList();
        explanation.setTitle(names.isEmpty() ? "第 " + day.getDayIndex() + " 天" : names.get(0) + (names.size() > 1 ? " — " + names.get(names.size() - 1) : ""));
        explanation.getReasons().add(String.format("当天安排 %d 个站点，交通约 %d 分钟、%s，预估花费 %s 元。",
                items.size(), value(day.getTravelMinutes()), distance(day.getDistanceM()), money(day.getCost())));
        long meals = items.stream().filter(item -> "meal".equals(item.getItemType())).count();
        long lodgings = items.stream().filter(item -> "lodging".equals(item.getItemType())).count();
        long mustVisit = items.stream().filter(item -> Boolean.TRUE.equals(item.getMustVisit())).count();
        List<String> parts = new ArrayList<>();
        if (meals > 0) parts.add(meals + " 个餐饮点");
        if (lodgings > 0) parts.add(lodgings + " 个住宿点");
        if (mustVisit > 0) parts.add(mustVisit + " 个指定必去点");
        explanation.getReasons().add(parts.isEmpty()
                ? "当天以游览点位为主，具体停留时长可在时间线中查看。"
                : "当天同时覆盖" + String.join("、", parts) + "，食宿与游览统一排入同一天。");
        if (!items.isEmpty()) {
            ItineraryItemVO first = items.get(0);
            if (first.getArriveTime() != null) {
                explanation.getReasons().add("首站 " + first.getPoiName() + " 的到达时间为 " + first.getArriveTime() + "，后续交通和停留依次衔接。");
            }
        }
        return explanation;
    }

    private List<String> tradeoffs(ItineraryDetailVO detail) {
        List<String> result = new ArrayList<>();
        Map<String, Object> params = detail.getParams() == null ? Map.of() : detail.getParams();
        Object lodgingIds = params.get("lodgingPoiIds");
        if (lodgingIds instanceof List<?> ids && ids.stream().allMatch(id -> id != null && id.equals(ids.get(0)))) {
            result.add("各晚指定同一家住宿，减少搬运行李；每日通勤距离以时间线中的实际交通为准。");
        }
        if ("low".equals(detail.getBudgetLevel()) || (detail.getBudgetAmount() != null && detail.getBudgetAmount().signum() > 0)) {
            result.add("当前行程带有预算约束，算法会在候选点与住宿成本之间权衡，因此不保证每个点位都是热度最高。");
        }
        if ("relaxed".equals(detail.getPace())) {
            result.add("轻松节奏优先控制每日交通与站点数量，可能减少可打卡点位总数。");
        }
        return result;
    }

    private static int value(Integer number) {
        return number == null ? 0 : number;
    }

    private static String money(BigDecimal amount) {
        return amount == null ? "0" : amount.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String distance(Integer meters) {
        int value = value(meters);
        return value >= 1000 ? String.format("%.1f km", value / 1000.0) : value + " m";
    }
}
