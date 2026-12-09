package com.travel.community.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class PostDetailVO {

    private Long id;
    private Long userId;
    private String authorNickname;
    private String authorAvatar;
    private String title;
    private String content;
    private String coverUrl;
    private List<String> imageUrls;
    private List<PoiBriefVO> pois;
    private Integer likeCount;
    private Integer commentCount;
    private Integer viewCount;
    /** 当前登录用户是否已点赞；游客为 false */
    private Boolean liked;
    /** 是否已购晒单 */
    private Boolean verifiedPurchase;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
