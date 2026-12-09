package com.travel.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 帖子 / POI 统一评论。parent_id=0 为一级评论，只做两层结构：
 * 回复的 parent_id 始终指向一级评论，被回复人记录在 reply_to_user_id。
 */
@Data
@TableName("comment_info")
public class CommentInfo {

    public static final String TARGET_POST = "POST";
    public static final String TARGET_POI = "POI";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String targetType;
    private Long targetId;
    private Long userId;
    private Long parentId;
    private Long replyToUserId;
    private String content;
    private Integer likeCount;
    private Integer status;
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
