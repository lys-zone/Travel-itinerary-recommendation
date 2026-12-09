package com.travel.poi.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class PoiVO {

    private Long id;
    private String name;
    private String categoryL1;
    private String categoryL2;
    private String categoryL3;
    private String adname;
    private String address;
    private String businessArea;
    private BigDecimal rating;
    private BigDecimal avgCost;
    private BigDecimal lng;
    private BigDecimal lat;
    private String geohash;
    private String groupKey;
    private Integer plannable;
    private Integer feeType;

    /** 距查询点的直线距离（米）。未传坐标时为 null */
    private Double distance;

    /** 封面图（首图，已升 https）。约 20% 的 POI 没有图片，此时为 null */
    private String coverUrl;
}
