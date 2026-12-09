package com.travel.search;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 帖子索引同步行：帖子主表 + 作者信息 + 关联 POI 的扁平结果。
 */
@Data
public class PostIndexRow {

    private Long id;
    private String title;
    private String content;
    private Long authorId;
    private String authorNickname;
    private String authorAvatar;
    private String coverUrl;
    private Integer likeCount;
    private Integer commentCount;
    private Integer viewCount;
    private LocalDateTime createdAt;
    private Integer status;
    /** GROUP_CONCAT 结果，逗号分隔 */
    private String poiIds;
    private String poiNames;
}
