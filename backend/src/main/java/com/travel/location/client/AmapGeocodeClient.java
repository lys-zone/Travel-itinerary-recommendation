package com.travel.location.client;

import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.location.dto.AmapGeoResponse;
import com.travel.location.dto.GeoPointVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * 高德地理编码代理：把用户输入的地址转成经纬度。
 * <p>
 * 放在后端而不是前端直连，避免 Web 服务 Key 暴露在浏览器；
 * Key 未配置或高德不可达时返回 503，前端提示改用手动选点。
 */
@Slf4j
@Component
public class AmapGeocodeClient {

    private final RestClient restClient;
    private final String key;

    public AmapGeocodeClient(@Value("${travel.amap.key:}") String key) {
        this.key = key;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.restClient = RestClient.builder()
                .baseUrl("https://restapi.amap.com")
                .requestFactory(factory)
                .build();
    }

    public GeoPointVO geocode(String address) {
        if (!StringUtils.hasText(key)) {
            throw new BizException(ErrorCode.GEOCODE_UNAVAILABLE, "未配置地址解析服务，请改用手动选点");
        }
        AmapGeoResponse response;
        try {
            response = restClient.get()
                    .uri(builder -> builder.path("/v3/geocode/geo")
                            .queryParam("key", key)
                            .queryParam("address", address)
                            .queryParam("city", "杭州")
                            .build())
                    .retrieve()
                    .body(AmapGeoResponse.class);
        } catch (RestClientException e) {
            log.warn("高德地址解析失败：{}", e.getMessage());
            throw new BizException(ErrorCode.GEOCODE_UNAVAILABLE);
        }
        if (response == null || !"1".equals(response.status())
                || response.geocodes() == null || response.geocodes().isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "没有找到这个地址，请换个说法或直接搜索地点");
        }
        AmapGeoResponse.Geocode geocode = response.geocodes().get(0);
        String[] parts = geocode.location() == null ? new String[0] : geocode.location().split(",");
        if (parts.length != 2) {
            throw new BizException(ErrorCode.GEOCODE_UNAVAILABLE);
        }
        GeoPointVO vo = new GeoPointVO();
        String name = StringUtils.hasText(geocode.formattedAddress())
                ? geocode.formattedAddress() : address;
        vo.setName(name);
        vo.setAddress(geocode.formattedAddress());
        vo.setLng(new BigDecimal(parts[0].trim()));
        vo.setLat(new BigDecimal(parts[1].trim()));
        return vo;
    }
}
