package com.travel.assistant.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 意图解析结果；source 区分模型解析与规则兜底 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class IntentResult {

    private String understood;
    private IntentSlots slots;
    private List<String> missing = new ArrayList<>();
    private List<String> warnings = new ArrayList<>();
    private double confidence;
    private String source;

    /** 语义化追问：只在真正影响规划时出现，可一键回答 */
    private List<Clarification> clarifications = new ArrayList<>();

    /** 识别把握不足时为 true，前端需要用户确认后再生成 */
    private boolean needsConfirm;
}
