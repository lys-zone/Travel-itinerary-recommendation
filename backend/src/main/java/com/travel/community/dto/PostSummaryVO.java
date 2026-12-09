package com.travel.community.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 列表项：不返回正文全文，减少列表响应体积。
 */
@Data
public class PostSummaryVO {

    private Long id;
    private Long userId;
    private String authorNickname;
    private String authorAvatar;
    private String title;
    private String coverUrl;
    private Integer likeCount;
    private Integer commentCount;
    private Integer viewCount;
    private LocalDateTime createdAt;
    /** 关联 POI 名称，前端做标签展示 */
    private List<String> poiNames;
    /** 是否已购晒单 */
    private Boolean verifiedPurchase;
}
