package com.travel.mq;

import com.travel.config.MqProperties;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * MQ 投递统一入口。
 * <p>
 * 开启 publisher confirm，投递失败或未确认返回 false，由调用方回落本地处理；
 * 投递放在有界线程池里执行，超过 publish-timeout-ms 立即回落，
 * 避免 Broker 不可达时的连接重试把业务线程拖住数秒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MqPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final MqProperties properties;

    private final ThreadPoolExecutor publishExecutor = new ThreadPoolExecutor(
            4, 4, 60L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),
            runnable -> {
                Thread thread = new Thread(runnable, "mq-publish");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    public boolean publish(String routingKey, Object payload) {
        return publish(routingKey, payload, null);
    }

    /**
     * 带消息级 TTL 的投递。
     * <p>
     * 订单延迟队列依赖消息自身的 expiration 决定关单时间，
     * 避免把超时时间写死在队列参数里导致改配置就要重建队列。
     */
    public boolean publish(String routingKey, Object payload, Long expirationMs) {
        if (!properties.isEnabled()) {
            log.debug("MQ 已关闭，跳过投递：routingKey={}", routingKey);
            return false;
        }
        Future<Boolean> future = null;
        try {
            future = publishExecutor.submit(() -> doPublish(routingKey, payload, expirationMs));
            return future.get(properties.getPublishTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("MQ 投递超时（>{}ms），调用方回落本地处理：routingKey={}",
                    properties.getPublishTimeoutMs(), routingKey);
            return false;
        } catch (Exception e) {
            if (future != null) {
                future.cancel(true);
            }
            log.warn("MQ 投递失败，调用方可回落本地处理：routingKey={}, error={}",
                    routingKey, e.getMessage());
            return false;
        }
    }

    private boolean doPublish(String routingKey, Object payload, Long expirationMs) throws Exception {
        CorrelationData correlation = new CorrelationData(UUID.randomUUID().toString());
        if (expirationMs == null) {
            rabbitTemplate.convertAndSend(properties.getExchange(), routingKey, payload, correlation);
        } else {
            rabbitTemplate.convertAndSend(properties.getExchange(), routingKey, payload, message -> {
                message.getMessageProperties().setExpiration(String.valueOf(expirationMs));
                return message;
            }, correlation);
        }
        CorrelationData.Confirm confirm = correlation.getFuture().get(1, TimeUnit.SECONDS);
        if (confirm != null && !confirm.isAck()) {
            log.warn("MQ 投递未确认：routingKey={}, reason={}", routingKey, confirm.getReason());
            return false;
        }
        return true;
    }

    @PreDestroy
    public void shutdown() {
        publishExecutor.shutdownNow();
    }
}
