package com.travel.search;

import com.travel.config.EsProperties;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * ES 查询降级执行器。
 * <p>
 * ES 关闭、超时或异常时统一回落 MySQL，业务层不重复写 try/catch。
 * 查询放在有界线程池中执行，超过 query-timeout-ms 立即回落，
 * 避免 ES 节点不可达时把请求线程拖住数秒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EsQueryExecutor {

    private final EsProperties properties;

    private final ThreadPoolExecutor esExecutor = new ThreadPoolExecutor(
            4, 4, 60L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32),
            runnable -> {
                Thread thread = new Thread(runnable, "es-query");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    public <T> T execute(String operation, Supplier<T> esCall, Supplier<T> mysqlFallback) {
        if (!properties.isEnabled()) {
            return mysqlFallback.get();
        }
        Future<T> future = null;
        try {
            future = esExecutor.submit(esCall::get);
            return future.get(properties.getQueryTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("ES {} 超时（>{}ms），回落 MySQL", operation, properties.getQueryTimeoutMs());
            return mysqlFallback.get();
        } catch (Exception e) {
            if (future != null) {
                future.cancel(true);
            }
            log.warn("ES {} 失败，回落 MySQL：{}", operation, e.getMessage());
            return mysqlFallback.get();
        }
    }

    @PreDestroy
    public void shutdown() {
        esExecutor.shutdownNow();
    }
}
