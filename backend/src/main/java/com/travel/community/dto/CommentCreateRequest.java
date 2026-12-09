package com.travel.community.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CommentCreateRequest {

    @NotBlank(message = "评论内容不能为空")
    @Size(max = 1000, message = "评论不能超过 1000 字")
    private String content;

    /** 回复某条评论时传其 ID；回复二级评论时后端会归一到一级评论 */
    private Long parentId;

    /** 展示“回复 @昵称”用；不传时默认取父评论作者 */
    private Long replyToUserId;
}
