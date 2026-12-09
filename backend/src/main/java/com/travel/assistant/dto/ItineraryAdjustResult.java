package com.travel.assistant.dto;

import com.travel.itinerary.dto.ItineraryDetailVO;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 对话调整结果；重规划只返回参数，不覆盖原行程。 */
@Data
public class ItineraryAdjustResult {

    private String action;
    private String message;
    private boolean requiresConfirmation;
    /** 名称命中多条，需要用户回复序号选择 */
    private boolean requiresChoice;
    /** 待选条目（index 从 1 开始，用户回复该数字即可） */
    private List<Choice> candidates = new ArrayList<>();
    /** 候选总数；超过一页时前端提示「换一批」 */
    private int choiceTotal;
    /** 是否还有未展示的候选（候选超过 8 个时） */
    private boolean hasMoreChoices;
    private boolean applied;
    private ItineraryDetailVO detail;
    private Map<String, Object> replanQuery;
    private List<String> warnings = new ArrayList<>();
    /** 一句话包含多个动作时的逐条结果 */
    private List<Outcome> results = new ArrayList<>();

    /** 需要用户用序号选定的条目；POI 候选时 poiId 有值 */
    @Data
    public static class Choice {
        private int index;
        private Long itemId;
        private Long poiId;
        private Integer dayIndex;
        private String name;
        private String itemType;
        private String label;
    }

    /** 单条动作执行结果 */
    @Data
    public static class Outcome {
        private String action;
        private String message;

        public Outcome() {
        }

        public Outcome(String action, String message) {
            this.action = action;
            this.message = message;
        }
    }
}
