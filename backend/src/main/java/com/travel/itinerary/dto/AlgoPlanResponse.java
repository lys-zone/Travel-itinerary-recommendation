package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * 算法服务 /plan 响应体。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AlgoPlanResponse(
        @JsonProperty("request_id") String requestId,
        @JsonProperty("model_version") String modelVersion,
        @JsonProperty("latency_ms") Integer latencyMs,
        List<PlanDay> days,
        PlanSummary summary,
        PlanParamsSnapshot params,
        AlnsStats alns) {
}
