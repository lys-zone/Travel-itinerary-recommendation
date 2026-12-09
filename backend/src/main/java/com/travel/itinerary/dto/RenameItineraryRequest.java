package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 行程重命名：只改标题，不触发重算。
 */
@Data
public class RenameItineraryRequest {

    @NotBlank(message = "标题不能为空")
    @Size(max = 64, message = "标题最多 64 个字符")
    private String title;
}
