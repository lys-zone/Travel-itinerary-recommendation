package com.travel.behavior.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

@Data
public class BehaviorEventRequest {

    private Long poiId;

    @NotBlank(message = "不能为空")
    @Pattern(regexp = "impression|click|detail|favorite|unfavorite|rate|plan_add|plan_remove",
            message = "不支持的事件类型")
    private String type;

    /** 评分类事件的取值，1-5 */
    private BigDecimal score;

    /** 关联的推荐请求号，用于离线归因 */
    private String requestId;

    /** 场景上下文，如 {page:'home', position:3} */
    private Map<String, Object> context;
}
