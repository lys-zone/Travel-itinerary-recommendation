package com.travel.assistant.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 与行程日期对齐的天气预报与穿衣提示；不可用时 available=false 且前端隐藏。 */
@Data
public class ItineraryWeatherVO {

    private boolean available;
    private List<Day> days = new ArrayList<>();
    /** 不可用原因，仅用于排查，不直接展示给用户 */
    private String message;

    @Data
    public static class Day {
        private LocalDate date;
        private String week;
        private String dayWeather;
        private String nightWeather;
        private Integer dayTemp;
        private Integer nightTemp;
        private String dayWind;
        private String dayPower;
        private String tip;
    }
}
