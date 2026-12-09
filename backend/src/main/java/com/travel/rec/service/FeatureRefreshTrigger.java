package com.travel.rec.service;

import com.travel.rec.client.RecAlgoClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 交易行为触发的算法特征刷新（去抖）。
 * <p>
 * 购买/退款会写入 interaction，但算法侧特征有 TTL 缓存。这里在行为消费成功后
 * 用 Redis 锁做窗口去抖：同一窗口内只触发一次全量 reload，异步执行，
 * 算法不可用或 Redis 异常时静默忽略，不影响交易链路。
 */
@Slf4j
@Component
public class FeatureRefreshTrigger {

    private static final String LOCK_KEY = "algo:feature:reload:lock";

    private final StringRedisTemplate redisTemplate;
    private final RecAlgoClient algoClient;
    private final long windowSeconds;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "algo-feature-reload");
        thread.setDaemon(true);
        return thread;
    });

    public FeatureRefreshTrigger(StringRedisTemplate redisTemplate,
                                 RecAlgoClient algoClient,
                                 @Value("${travel.algo.feature-refresh-window-seconds:60}") long windowSeconds) {
        this.redisTemplate = redisTemplate;
        this.algoClient = algoClient;
        this.windowSeconds = windowSeconds;
    }

    /** 请求刷新：窗口内只放行一次，实际调用在线程池异步执行 */
    public void requestRefresh() {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(LOCK_KEY, "1", Duration.ofSeconds(windowSeconds));
            if (!Boolean.TRUE.equals(acquired)) {
                return;
            }
            executor.execute(() -> {
                long start = System.currentTimeMillis();
                boolean ok = algoClient.reload();
                log.info("算法特征刷新{}，耗时 {} ms", ok ? "完成" : "失败",
                        System.currentTimeMillis() - start);
            });
        } catch (Exception e) {
            log.warn("触发算法特征刷新失败（忽略）：{}", e.getMessage());
        }
    }
}
