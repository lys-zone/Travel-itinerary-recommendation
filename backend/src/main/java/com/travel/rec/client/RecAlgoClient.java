package com.travel.rec.client;

import com.travel.rec.dto.AlgoRecallRequest;
import com.travel.rec.dto.AlgoRecallResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.Optional;

/**
 * 推荐算法服务客户端。
 * <p>
 * 超时保护 + 失败降级：算法服务未启动、超时或返回非 2xx 时返回 empty，
 * 由上层改用数据库兜底，保证首页推荐在算法侧故障时仍可用。
 */
@Slf4j
@Component
public class RecAlgoClient {

    private final RestClient restClient;

    public RecAlgoClient(@Value("${travel.algo.base-url:http://127.0.0.1:8000}") String baseUrl,
                         @Value("${travel.algo.connect-timeout-ms:600}") int connectTimeoutMs,
                         @Value("${travel.algo.read-timeout-ms:2000}") int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    public Optional<AlgoRecallResponse> recall(AlgoRecallRequest request) {
        try {
            AlgoRecallResponse response = restClient.post()
                    .uri("/recall")
                    .body(request)
                    .retrieve()
                    .body(AlgoRecallResponse.class);
            return Optional.ofNullable(response);
        } catch (RestClientException e) {
            log.warn("推荐算法服务调用失败，降级查库：{}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 触发算法重建 POI 特征缓存；失败只记日志，不影响调用方链路。
     *
     * @return true=刷新成功
     */
    public boolean reload() {
        try {
            restClient.post()
                    .uri("/reload")
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            log.warn("算法特征刷新失败（忽略）：{}", e.getMessage());
            return false;
        }
    }
}
