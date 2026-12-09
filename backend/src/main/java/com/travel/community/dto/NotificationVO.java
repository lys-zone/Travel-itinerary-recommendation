package com.travel.community.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class NotificationVO {

    private Long id;
    private String type;
    private String targetType;
    private Long targetId;
    private Long actorId;
    private String actorNickname;
    private String actorAvatar;
    private String content;
    private Integer readFlag;
    private LocalDateTime createdAt;
}
