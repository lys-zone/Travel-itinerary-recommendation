package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 算法服务 /legs 响应体，字段与 travel.Leg.as_dict() 一致。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AlgoLegsResponse(List<Leg> legs) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Leg(
            @JsonAlias("distance_m") Integer distanceM,
            Integer minutes,
            Double cost,
            String mode) {
    }
}
