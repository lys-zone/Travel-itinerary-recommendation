package com.travel.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ES / RabbitMQ 可观测健康信息。
 * <p>
 * 只展示连通性，不把整体健康状态置为 DOWN；两个组件都是可选依赖，
 * 停机时业务应自行降级，而不是让 backend 容器被重启。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OptionalDependenciesHealthIndicator implements HealthIndicator {

    private final ElasticsearchClient elasticsearchClient;
    private final RabbitTemplate rabbitTemplate;
    private final MqProperties mqProperties;

    @Override
    public Health health() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("elasticsearch", checkElasticsearch());
        details.put("rabbitmq", checkRabbitmq());
        return Health.up().withDetails(details).build();
    }

    private Map<String, Object> checkElasticsearch() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.put("status", elasticsearchClient.ping().value() ? "up" : "down");
        } catch (Exception e) {
            result.put("status", "down");
            result.put("error", e.getMessage());
        }
        return result;
    }

    private Map<String, Object> checkRabbitmq() {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!mqProperties.isEnabled()) {
            result.put("status", "disabled");
            return result;
        }
        try {
            rabbitTemplate.execute(channel -> {
                channel.queueDeclarePassive(mqProperties.getDlq());
                return null;
            });
            result.put("status", "up");
        } catch (Exception e) {
            result.put("status", "down");
            result.put("error", e.getMessage());
        }
        return result;
    }
}
