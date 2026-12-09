package com.travel.search;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * POI 索引同步的数据库投影。
 * <p>
 * tags 和 cover_url 由 SQL 聚合而成，避免同步时逐条回查标签表与图片表。
 */
@Data
public class PoiIndexRow {

    private Long id;
    private String name;
    private String address;
    private String tags;
    private String categoryL1;
    private String categoryL2;
    private String categoryL3;
    private String adname;
    private String adcode;
    private String businessArea;
    private String geohash;
    private String groupKey;
    private Integer feeType;
    private Integer categoryRank;
    private BigDecimal rating;
    private BigDecimal avgCost;
    private BigDecimal lng;
    private BigDecimal lat;
    private Integer plannable;
    private Integer status;
    private String coverUrl;
    private LocalDateTime updatedAt;
}
