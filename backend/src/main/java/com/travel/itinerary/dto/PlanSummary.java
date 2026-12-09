package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 行程质量摘要（算法服务 summary 快照）。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlanSummary {

    /** 是否满足全部硬约束（预算/必去点/每天有内容） */
    private Boolean feasible;
    /** 仅在候选池为空等失败场景出现 */
    private String reason;
    private Integer days;
    private Integer nights;
    @JsonAlias("total_pois")
    private Integer totalPois;
    @JsonAlias("total_travel_minutes")
    private Integer totalTravelMinutes;
    @JsonAlias("total_distance_m")
    private Integer totalDistanceM;
    @JsonAlias("total_cost")
    private Double totalCost;
    @JsonAlias("total_score")
    private Double totalScore;
    @JsonAlias("time_utilization")
    private Double timeUtilization;
    private Double objective;
    @JsonAlias("over_budget_days")
    private List<Integer> overBudgetDays;
    @JsonAlias("budget_per_day")
    private Double budgetPerDay;
    @JsonAlias("must_visit_total")
    private Integer mustVisitTotal;
    @JsonAlias("unmet_must_visit")
    private List<Long> unmetMustVisit;
    @JsonAlias("lodging_notices")
    private List<String> lodgingNotices;
}
