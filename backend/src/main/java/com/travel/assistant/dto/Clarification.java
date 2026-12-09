package com.travel.assistant.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 语义化追问：一个问题配一组可点选的答案，避免让用户面对字段名 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Clarification {

    private String field;
    private String question;
    private List<Option> options = new ArrayList<>();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Option {
        private String label;
        /** 与 IntentSlots 对齐的取值，如 2 / relaxed / family */
        private String value;
    }
}
