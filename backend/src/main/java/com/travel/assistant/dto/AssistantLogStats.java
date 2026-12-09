package com.travel.assistant.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
public class AssistantLogStats {

    private long total;
    private Double avgConfidence;
    private Double avgLatencyMs;
    private long withMissing;
    private long withWarnings;
    private long reviewed;
    private long correct;
    /** 仅基于人工反馈样本，无反馈时为 null */
    private Double accuracy;
    private int days;
    private Map<String, Long> sourceCounts = new LinkedHashMap<>();
}
