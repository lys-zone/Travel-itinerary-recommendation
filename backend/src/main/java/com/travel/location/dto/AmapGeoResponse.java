package com.travel.location.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** 高德地理编码响应（只取需要的字段）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AmapGeoResponse(String status, String info, List<Geocode> geocodes) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Geocode(
            @JsonProperty("formatted_address") String formattedAddress,
            String location,
            String level) {
    }
}
