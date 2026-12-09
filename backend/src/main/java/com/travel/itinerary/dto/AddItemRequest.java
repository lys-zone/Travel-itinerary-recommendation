package com.travel.itinerary.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 手动添加点位：插到当天住宿之前，停留与消费取默认值 */
@Data
public class AddItemRequest {

    @NotNull(message = "dayIndex 不能为空")
    @Min(value = 1, message = "天数从 1 开始")
    private Integer dayIndex;

    @NotNull(message = "poiId 不能为空")
    private Long poiId;

    /** 插入到该条目之后；为空表示插到当天末尾（住宿之前） */
    private Long afterItemId;
}
