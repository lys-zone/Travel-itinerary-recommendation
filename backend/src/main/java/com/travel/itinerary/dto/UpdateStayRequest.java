package com.travel.itinerary.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 修改单个站点的停留时长（分钟），改完重算当天时刻与交通 */
@Data
public class UpdateStayRequest {

    @NotNull(message = "stayMinutes 不能为空")
    @Min(value = 15, message = "停留至少 15 分钟")
    @Max(value = 480, message = "停留最多 480 分钟")
    private Integer stayMinutes;
}
