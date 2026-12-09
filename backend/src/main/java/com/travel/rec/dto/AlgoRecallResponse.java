package com.travel.rec.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * 算法服务 /recall 响应体。算法侧字段是 snake_case，这里显式映射，
 * 避免为了对齐它而修改全局 Jackson 命名策略（会连带影响前端接口）。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AlgoRecallResponse(
        @JsonProperty("request_id") String requestId,
        @JsonProperty("model_version") String modelVersion,
        @JsonProperty("latency_ms") Integer latencyMs,
        List<Candidate> candidates,
        @JsonProperty("route_stats") Map<String, Object> routeStats) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Candidate(
            @JsonProperty("poi_id") Long poiId,
            String name,
            @JsonProperty("category_l1") String categoryL1,
            @JsonProperty("category_l2") String categoryL2,
            String adname,
            Double lng,
            Double lat,
            Double rating,
            @JsonProperty("avg_cost") Double avgCost,
            @JsonProperty("cost_estimate") Double costEstimate,
            @JsonProperty("stay_minutes") Integer stayMinutes,
            @JsonProperty("distance_m") Integer distanceM,
            Double score,
            Map<String, Double> routes,
            @JsonProperty("open_now") Boolean openNow,
            @JsonProperty("hours_source") String hoursSource,
            String reason) {
    }
}
