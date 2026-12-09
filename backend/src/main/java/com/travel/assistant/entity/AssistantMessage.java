package com.travel.assistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 对话消息；卡片等结构化内容放在 payloadJson */
@Data
@TableName("assistant_message")
public class AssistantMessage {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long conversationId;
    /** user / assistant */
    private String role;
    /** text / card */
    private String type;
    private String content;
    private String payloadJson;
    private LocalDateTime createdAt;
}
