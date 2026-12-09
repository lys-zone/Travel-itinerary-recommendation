package com.travel.assistant.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 会话消息回显；卡片内容在 payload 中 */
@Data
public class ChatMessageVO {

    private Long id;
    /** user / assistant */
    private String role;
    /** text / card */
    private String type;
    private String content;
    private Object payload;
    private LocalDateTime createdAt;
}
