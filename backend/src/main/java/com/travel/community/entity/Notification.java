package com.travel.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内通知。当前由评论事件写入，type=COMMENT，target_type=COMMENT。
 */
@Data
@TableName("notification")
public class Notification {

    public static final String TYPE_COMMENT = "COMMENT";
    public static final String TYPE_PAYMENT = "PAYMENT";
    public static final String TYPE_REFUND = "REFUND";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String type;
    private String targetType;
    private Long targetId;
    private Long actorId;
    private String content;
    private Integer readFlag;
    private LocalDateTime createdAt;
}
