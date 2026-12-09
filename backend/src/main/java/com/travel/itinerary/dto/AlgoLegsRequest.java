package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * 算法服务 /legs 请求体：批量估算相邻两点交通（行程编辑后重算当天路线用）。
 */
public record AlgoLegsRequest(@JsonProperty("legs") List<Leg> legs) {

    public record Leg(
            @JsonProperty("from_lng") double fromLng,
            @JsonProperty("from_lat") double fromLat,
            @JsonProperty("to_lng") double toLng,
            @JsonProperty("to_lat") double toLat) {
    }
}
