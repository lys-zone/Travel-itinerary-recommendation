package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * 行程条目（算法服务输出的蛇形字段 ↔ 前端的驼峰字段）。
 * <p>
 * 反序列化用 {@link JsonAlias} 兼容 snake_case，序列化仍输出 camelCase，
 * 与既有接口（RecItemVO 等）保持一致。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlanItem {

    @JsonAlias("poi_id")
    private Long poiId;
    private String name;
    @JsonAlias("category_l1")
    private String categoryL1;
    @JsonAlias("category_l2")
    private String categoryL2;
    @JsonAlias("category_l3")
    private String categoryL3;
    @JsonAlias("item_type")
    private String itemType;
    private Integer seq;
    @JsonAlias("from_poi_id")
    private Long fromPoiId;
    @JsonAlias("arrive_time")
    private String arriveTime;
    @JsonAlias("leave_time")
    private String leaveTime;
    @JsonAlias("stay_minutes")
    private Integer stayMinutes;
    @JsonAlias("travel_minutes")
    private Integer travelMinutes;
    @JsonAlias("travel_distance_m")
    private Integer travelDistanceM;
    @JsonAlias("travel_cost")
    private Double travelCost;
    @JsonAlias("travel_mode")
    private String travelMode;
    @JsonAlias("cost_estimate")
    private Double costEstimate;
    private Double score;
    @JsonAlias("hours_source")
    private String hoursSource;
    private Double lng;
    private Double lat;
    @JsonAlias("must_visit")
    private Boolean mustVisit;
}
