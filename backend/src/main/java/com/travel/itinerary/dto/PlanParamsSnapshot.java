package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 生成参数快照（算法服务实际生效的参数，含画像回落后的默认值）。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlanParamsSnapshot {

    private Integer days;
    private Integer nights;
    private String pace;
    @JsonAlias("budget_level")
    private String budgetLevel;
    @JsonAlias("budget_amount")
    private Double budgetAmount;
    @JsonAlias("daily_budget")
    private Double dailyBudget;
    /** 同行人快照（影响类别偏好与住宿选择） */
    private String companion;
    @JsonAlias("day_start")
    private String dayStart;
    @JsonAlias("day_end")
    private String dayEnd;
    @JsonAlias("max_pois")
    private Integer maxPois;
    @JsonAlias("lodging_preference")
    private String lodgingPreference;
    @JsonAlias("must_visit_ids")
    private List<Long> mustVisitIds;
    @JsonAlias("must_visit_by_day")
    private List<List<Long>> mustVisitByDay;
    @JsonAlias("lodging_poi_ids")
    private List<Long> lodgingPoiIds;
    @JsonAlias("lodging_poi_id")
    private Long lodgingPoiId;
    @JsonAlias("start_date")
    private String startDate;
}
