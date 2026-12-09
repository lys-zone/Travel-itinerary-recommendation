package com.travel.itinerary.client;

import com.travel.itinerary.dto.AlgoLegsRequest;
import com.travel.itinerary.dto.AlgoLegsResponse;
import com.travel.itinerary.dto.AlgoPlanRequest;
import com.travel.itinerary.dto.AlgoPlanResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.Optional;

/**
 * 行程规划算法服务客户端。
 * <p>
 * 与推荐不同，行程规划（ALNS）单次求解需要 2~5 秒，因此读超时单独放宽；
 * 调用失败返回 empty，由上层转成 503 业务错误（行程必须由算法生成，不做降级兜底）。
 */
@Slf4j
@Component
public class ItineraryAlgoClient {

    private final RestClient restClient;

    public ItineraryAlgoClient(@Value("${travel.algo.base-url:http://127.0.0.1:8000}") String baseUrl,
                               @Value("${travel.algo.plan-connect-timeout-ms:1000}") int connectTimeoutMs,
                               @Value("${travel.algo.plan-read-timeout-ms:20000}") int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    public Optional<AlgoPlanResponse> plan(AlgoPlanRequest request) {
        try {
            AlgoPlanResponse response = restClient.post()
                    .uri("/plan")
                    .body(request)
                    .retrieve()
                    .body(AlgoPlanResponse.class);
            return Optional.ofNullable(response);
        } catch (RestClientException e) {
            log.warn("行程规划算法服务调用失败：{}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 批量估算相邻两点交通；失败返回 empty，由上层转成 503。 */
    public Optional<AlgoLegsResponse> legs(AlgoLegsRequest request) {
        try {
            AlgoLegsResponse response = restClient.post()
                    .uri("/legs")
                    .body(request)
                    .retrieve()
                    .body(AlgoLegsResponse.class);
            return Optional.ofNullable(response);
        } catch (RestClientException e) {
            log.warn("行程交通估算调用失败：{}", e.getMessage());
            return Optional.empty();
        }
    }
}
