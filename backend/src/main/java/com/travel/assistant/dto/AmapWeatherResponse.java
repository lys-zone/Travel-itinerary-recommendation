package com.travel.assistant.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** 高德天气 /v3/weather/weatherInfo?extensions=all 响应（预报按城市分组在 casts 里）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AmapWeatherResponse(String status, String info, List<ForecastGroup> forecasts) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ForecastGroup(String city, String adcode, String province, String reporttime,
                                List<Forecast> casts) {
    }

    public record Forecast(String date, String week, String dayweather, String nightweather,
                           String daytemp, String nighttemp, String daywind, String daypower,
                           String nightwind, String nightpower) {
    }
}
