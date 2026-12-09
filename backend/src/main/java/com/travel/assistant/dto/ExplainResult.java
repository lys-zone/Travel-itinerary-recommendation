package com.travel.assistant.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class ExplainResult {

    private String overview;
    private List<DayExplanation> days = new ArrayList<>();
    private List<String> tradeoffs = new ArrayList<>();
    private String source = "template";

    @Data
    public static class DayExplanation {
        private Integer day;
        private String title;
        private List<String> reasons = new ArrayList<>();
    }
}
