package com.travel.user.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class FavoriteVO {

    private Long poiId;
    private String name;
    private String categoryL1;
    private BigDecimal rating;
    private String address;
    private String adname;
    private BigDecimal lng;
    private BigDecimal lat;
    /** 首图（已升 https），约 20% 的 POI 为空，前端需占位 */
    private String coverUrl;
    /** POI 上下架状态，下架后收藏仍可展示但不建议再规划 */
    private Integer status;
    private LocalDateTime favoriteTime;
}
