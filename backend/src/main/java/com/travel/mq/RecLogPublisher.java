package com.travel.mq;

import com.travel.config.MqProperties;
import com.travel.rec.entity.RecLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 推荐日志投递入口：把 rec_log 写入从推荐请求线程挪到消费者。
 * <p>
 * 返回 false 表示 MQ 不可用，调用方回落到同步 insert，保证日志不丢。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RecLogPublisher {

    private static final String EVENT_TYPE = "rec.log";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publish(RecLog recLog) {
        RecLogMessage message = new RecLogMessage(
                recLog.getRequestId(),
                recLog.getUserId(),
                recLog.getScene(),
                recLog.getCandidatesJson(),
                recLog.getChosenJson(),
                recLog.getModelVersion(),
                recLog.getContextJson());
        return mqPublisher.publish(properties.getQueues().getRecLog(),
                MqMessage.of(EVENT_TYPE, message));
    }
}
