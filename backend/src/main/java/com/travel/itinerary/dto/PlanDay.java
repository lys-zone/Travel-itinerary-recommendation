package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 单日行程（算法服务输出）。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlanDay {

    @JsonAlias("day_index")
    private Integer dayIndex;
    private String date;
    private List<PlanItem> items;
    @JsonAlias("travel_minutes")
    private Integer travelMinutes;
    @JsonAlias("distance_m")
    private Integer distanceM;
    private Double cost;
    private Double score;
    @JsonAlias("lodging_poi_id")
    private Long lodgingPoiId;
}
