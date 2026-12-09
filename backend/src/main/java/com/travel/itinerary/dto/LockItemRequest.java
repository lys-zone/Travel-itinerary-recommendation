package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 设置/取消条目为必去点，同时同步行程参数快照里的 mustVisitIds。 */
@Data
public class LockItemRequest {

    @NotNull(message = "locked 不能为空")
    private Boolean locked;
}
