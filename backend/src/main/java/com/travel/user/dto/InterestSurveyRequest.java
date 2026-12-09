package com.travel.user.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 兴趣画像问卷：节奏、预算、同行人、常用天数、类别偏好。
 * 这些维度直接作为 S4 推荐召回与 S5 行程规划的输入。
 */
@Data
public class InterestSurveyRequest {

    @NotBlank(message = "不能为空")
    @Pattern(regexp = "relaxed|moderate|packed", message = "只能是 relaxed/moderate/packed")
    private String pace;

    @NotBlank(message = "不能为空")
    @Pattern(regexp = "low|medium|high", message = "只能是 low/medium/high")
    private String budgetLevel;

    @NotBlank(message = "不能为空")
    @Pattern(regexp = "solo|couple|family|friends", message = "只能是 solo/couple/family/friends")
    private String companion;

    @NotNull(message = "不能为空")
    @Min(value = 1, message = "至少 1 天")
    @Max(value = 15, message = "最多 15 天")
    private Integer preferredDays;

    @NotEmpty(message = "至少选择一个类别")
    @Size(max = 5, message = "最多选择 5 个类别")
    private List<String> categories;
}
