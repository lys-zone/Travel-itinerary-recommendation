package com.travel.assistant.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 行程内对话调整；confirmed=true 表示用户已确认预览中的变更。 */
@Data
public class ItineraryAdjustRequest {

    @NotNull(message = "itineraryId 不能为空")
    private Long itineraryId;

    @NotNull(message = "调整内容不能为空")
    @Size(max = 200, message = "调整内容不能超过 200 字")
    private String text;

    private Boolean confirmed = false;
}
