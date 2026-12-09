package com.travel.user.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class RatingVO {

    private Long poiId;
    private String name;
    private String categoryL1;
    private Integer score;
    /** POI 上下架状态：1 上架 0 下架 2 待审核；下架后评分仍保留，但不再可点进详情 */
    private Integer status;
    private LocalDateTime updatedAt;
}
