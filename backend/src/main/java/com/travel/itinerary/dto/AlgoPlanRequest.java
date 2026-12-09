package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * 算法服务 /plan 请求体，字段名与 algo/main.py 的 PlanRequest 一一对应。
 */
public record AlgoPlanRequest(
        @JsonProperty("user_id") Long userId,
        @JsonProperty("start_lng") double startLng,
        @JsonProperty("start_lat") double startLat,
        int days,
        Integer nights,
        String pace,
        @JsonProperty("budget_level") String budgetLevel,
        @JsonProperty("budget_amount") Double budgetAmount,
        @JsonProperty("daily_budget") Double dailyBudget,
        Map<String, Double> interests,
        String companion,
        @JsonProperty("preferred_tags") List<String> preferredTags,
        @JsonProperty("avoid_tags") List<String> avoidTags,
        @JsonProperty("strict_tag_filter") boolean strictTagFilter,
        @JsonProperty("start_date") String startDate,
        @JsonProperty("lodging_preference") String lodgingPreference,
        @JsonProperty("must_visit_ids") List<Long> mustVisitIds,
        @JsonProperty("must_visit_by_day") List<List<Long>> mustVisitByDay,
        @JsonProperty("lodging_poi_ids") List<Long> lodgingPoiIds,
        @JsonProperty("lodging_poi_id") Long lodgingPoiId,
        @JsonProperty("use_alns") boolean useAlns) {
}
