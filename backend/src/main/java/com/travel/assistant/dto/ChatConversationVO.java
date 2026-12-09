package com.travel.assistant.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 会话列表项 */
@Data
public class ChatConversationVO {

    private Long id;
    private String title;
    private Long activeItineraryId;
    private String preview;
    private LocalDateTime lastMessageAt;
}
