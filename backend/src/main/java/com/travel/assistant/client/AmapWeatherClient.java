package com.travel.assistant.client;

import com.travel.assistant.dto.AmapWeatherResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

/**
 * 高德天气预报（杭州固定 adcode）。
 * <p>
 * 与地址解析共用 AMAP_KEY；未配置或高德不可达时返回空列表，
 * 由调用方静默隐藏天气区块，不影响行程主体。
 */
@Slf4j
@Component
public class AmapWeatherClient {

    private static final String CITY_ADCODE = "330100";

    private final RestClient restClient;
    private final String key;

    public AmapWeatherClient(@Value("${travel.amap.key:}") String key) {
        this.key = key;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.restClient = RestClient.builder()
                .baseUrl("https://restapi.amap.com")
                .requestFactory(factory)
                .build();
    }

    public List<AmapWeatherResponse.Forecast> forecast() {
        if (!StringUtils.hasText(key)) {
            return List.of();
        }
        try {
            AmapWeatherResponse response = restClient.get()
                    .uri(builder -> builder.path("/v3/weather/weatherInfo")
                            .queryParam("key", key)
                            .queryParam("city", CITY_ADCODE)
                            .queryParam("extensions", "all")
                            .build())
                    .retrieve()
                    .body(AmapWeatherResponse.class);
            if (response == null || !"1".equals(response.status())
                    || response.forecasts() == null || response.forecasts().isEmpty()) {
                log.warn("高德天气返回无可用预报：{}", response == null ? "null" : response.info());
                return List.of();
            }
            return response.forecasts().stream()
                    .flatMap(group -> group.casts() == null ? Stream.empty() : group.casts().stream())
                    .toList();
        } catch (RestClientException e) {
            log.warn("高德天气请求失败：{}", e.getMessage());
            return List.of();
        }
    }
}
