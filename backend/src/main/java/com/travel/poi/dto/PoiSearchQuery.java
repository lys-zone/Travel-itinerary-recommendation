package com.travel.poi.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class PoiSearchQuery {

    /** 关键词，匹配名称与地址 */
    private String keyword;

    /** 一级类别，如 风景名胜 */
    private String category;

    /** 区县 adcode，如 330106 */
    private String adcode;

    @DecimalMin(value = "-180", message = "经度范围 -180 ~ 180")
    @DecimalMax(value = "180", message = "经度范围 -180 ~ 180")
    private BigDecimal lng;

    @DecimalMin(value = "-90", message = "纬度范围 -90 ~ 90")
    @DecimalMax(value = "90", message = "纬度范围 -90 ~ 90")
    private BigDecimal lat;

    /** 搜索半径（米），仅在传了经纬度时生效 */
    @Min(value = 100, message = "半径不能小于 100 米")
    @Max(value = 50000, message = "半径不能大于 50000 米")
    private Integer radius = 3000;

    /** 排序：rating（评分）/ distance（距离）/ id */
    private String sort = "rating";

    /** 是否可独立规划：1 可规划，0 微设施/非旅游类目；null 表示不过滤 */
    private Integer plannable;

    @Min(1)
    @Max(value = 1000, message = "页码不能超过 1000")
    private Integer page = 1;

    @Min(1)
    @Max(value = 50, message = "每页最多 50 条")
    private Integer size = 20;
}
