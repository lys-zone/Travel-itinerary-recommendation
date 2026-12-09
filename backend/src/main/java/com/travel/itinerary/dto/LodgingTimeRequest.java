package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 调整住宿入住时间请求，格式 HH:mm */
@Data
public class LodgingTimeRequest {

    @NotBlank(message = "arriveTime 不能为空")
    private String arriveTime;
}
