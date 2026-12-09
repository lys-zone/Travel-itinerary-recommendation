package com.travel.assistant.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 对话里的行程卡片：只含展示所需字段，避免把整份行程结构塞进消息 */
@Data
public class ChatCard {

    private String kind = "itinerary";
    private Long itineraryId;
    private String title;
    private Integer days;
    private Integer nights;
    private BigDecimal totalCost;
    private Integer totalTravelMinutes;
    private Integer totalPois;
    private Boolean feasible;
    private String reason;
    /** 识别回显，例如「我理解成：08-15 起 2 天…」 */
    private String understood;
    private List<String> assumptions = new ArrayList<>();
    private List<String> warnings = new ArrayList<>();
    private List<Day> dayList = new ArrayList<>();

    @Data
    public static class Day {
        private Integer dayIndex;
        private String date;
        private List<Item> items = new ArrayList<>();
    }

    @Data
    public static class Item {
        private String name;
        private String arriveTime;
        private Integer stayMinutes;
        /** visit / meal / lodging */
        private String itemType;
    }
}
