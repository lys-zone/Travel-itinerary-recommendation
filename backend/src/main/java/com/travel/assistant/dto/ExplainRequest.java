package com.travel.assistant.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ExplainRequest {

    @NotNull(message = "行程 ID 不能为空")
    private Long itineraryId;

    @Min(value = 1, message = "天数至少为 1")
    @Max(value = 15, message = "天数最多为 15")
    private Integer day;
}
