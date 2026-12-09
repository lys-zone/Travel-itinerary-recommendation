package com.travel.rec.dto;

import lombok.Data;

import java.util.Map;

/**
 * 首页推荐卡片。routes 保留各路召回得分，便于前端调试与论文复现实验。
 */
@Data
public class RecItemVO {

    private Long id;
    private String name;
    private String categoryL1;
    private String categoryL2;
    private String adname;
    /** 封面图（首图，已升 https）。无图时为 null */
    private String coverUrl;
    private Double lng;
    private Double lat;    private Double rating;
    private Double avgCost;
    /** 单次消费估算（元）：餐饮取真实人均并截断，住宿/门票按类别先验，不等同于真实票价 */
    private Double costEstimate;
    /** 建议停留时长（分钟）：按类别先验估算，行程规划用于时间预算 */
    private Integer stayMinutes;
    private Integer distance;
    private Double score;
    private String reason;
    private Map<String, Double> routes;
    /** 现在是否营业；时段缺失时为按类别默认值推算的结果 */
    private Boolean openNow;
    /** real=真实营业时间，default=类别默认时段 */
    private String hoursSource;
}
