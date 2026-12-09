package com.travel.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/** 对话请求；conversationId 为空时新建会话 */
@Data
public class ChatRequest {

    private Long conversationId;

    @NotBlank(message = "请输入内容")
    @Size(max = 500, message = "单条消息最多 500 字")
    private String text;

    private BigDecimal lng;
    private BigDecimal lat;

    /** 从行程详情页打开时带入，用于把后续指令作用在这份行程上 */
    private Long itineraryId;
}
