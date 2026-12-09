package com.travel.community.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class CommentVO {

    private Long id;
    private Long userId;
    private String nickname;
    private String avatar;
    private Long parentId;
    private Long replyToUserId;
    private String replyToNickname;
    private String content;
    private Integer likeCount;
    private LocalDateTime createdAt;
    /** 仅一级评论返回其回复列表 */
    private List<CommentVO> replies;
}
