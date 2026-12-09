package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 替换行程条目：只用新 POI 替换当前站点，停留时长沿用原条目。 */
@Data
public class ReplaceItemRequest {

    @NotNull(message = "poiId 不能为空")
    private Long poiId;
}
