package com.travel.assistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 解析评测日志；不保存原文，只保留文本哈希与结构化结果。 */
@Data
@TableName("assistant_log")
public class AssistantLog {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String anonymousId;
    private String textHash;
    private String source;
    private String slotsJson;
    private String missingJson;
    private String warningsJson;
    private Double confidence;
    private Integer latencyMs;
    /** NULL=未人工反馈，1=正确，0=错误 */
    private Integer correct;
    private LocalDateTime createdAt;
}
