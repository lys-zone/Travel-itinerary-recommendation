package com.travel.assistant.dto;

import com.travel.itinerary.dto.ItineraryVO;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 一句话草稿结果：理解结果 + 未落库的行程预览 + 为补齐信息所做的假设 */
@Data
public class AssistantDraftResult {

    private IntentResult intent;

    /** 目的地不在覆盖范围或算法失败时为空 */
    private ItineraryVO draft;

    /** 例如「没说玩几天，先按 2 天排」，前端需要原样展示 */
    private List<String> assumptions = new ArrayList<>();
}
