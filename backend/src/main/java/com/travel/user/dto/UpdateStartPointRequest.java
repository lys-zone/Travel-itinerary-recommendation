package com.travel.user.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/** 保存常用出发点：预设、POI、浏览器定位或地址解析结果。 */
@Data
public class UpdateStartPointRequest {

    @NotBlank(message = "来源不能为空")
    @Pattern(regexp = "preset|poi|geolocation|address", message = "不支持的出发点来源")
    private String source;

    @Size(max = 32, message = "预设标识最多 32 个字符")
    private String key;

    @NotBlank(message = "出发地名称不能为空")
    @Size(max = 128, message = "出发地名称最多 128 个字符")
    private String name;

    @NotNull(message = "经度不能为空")
    @DecimalMin(value = "-180", message = "经度超出范围")
    @DecimalMax(value = "180", message = "经度超出范围")
    private BigDecimal lng;

    @NotNull(message = "纬度不能为空")
    @DecimalMin(value = "-90", message = "纬度超出范围")
    @DecimalMax(value = "90", message = "纬度超出范围")
    private BigDecimal lat;
}
