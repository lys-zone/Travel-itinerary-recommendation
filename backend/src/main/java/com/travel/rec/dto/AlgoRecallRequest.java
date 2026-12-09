package com.travel.rec.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * 算法服务 /recall 请求体，字段名与 algo/main.py 的 RecallRequest 一一对应。
 */
public record AlgoRecallRequest(
        @JsonProperty("user_id") Long userId,
        double lng,
        double lat,
        int limit,
        Map<String, Double> interests,
        Profile profile,
        @JsonProperty("exclude_poi_ids") List<Long> excludePoiIds,
        @JsonProperty("max_distance_m") int maxDistanceM,
        @JsonProperty("open_now") boolean openNow,
        @JsonProperty("max_stay") int maxStay,
        /** 探索种子：每次请求新生成，让近似同分候选有机会换人，避免首页固化 */
        Long seed,
        @JsonProperty("explore_temp") double exploreTemp,
        /** 一级类别过滤（首页分类 tab）；null 表示不限 */
        String category) {

    public record Profile(
            String pace,
            @JsonProperty("budget_level") String budgetLevel,
            String companion,
            @JsonProperty("budget_amount") Double budgetAmount) {
    }
}
