package com.travel.assistant.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Schema(description = "自然语言行程需求")
public class IntentParseRequest {

    private String text;

    @DecimalMin(value = "-180", message = "经度范围 -180 ~ 180")
    @DecimalMax(value = "180", message = "经度范围 -180 ~ 180")
    private BigDecimal lng;

    @DecimalMin(value = "-90", message = "纬度范围 -90 ~ 90")
    @DecimalMax(value = "90", message = "纬度范围 -90 ~ 90")
    private BigDecimal lat;
}
