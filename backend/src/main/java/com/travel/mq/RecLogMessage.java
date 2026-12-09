package com.travel.mq;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 推荐日志 MQ 消息体：字段与 rec_log 落库字段一一对应，只带离线分析需要的紧凑结构。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RecLogMessage {

    private String requestId;
    private Long userId;
    private String scene;
    private String candidatesJson;
    private String chosenJson;
    private String modelVersion;
    private String contextJson;
}
