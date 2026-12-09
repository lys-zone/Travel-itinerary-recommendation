package com.travel.location.controller;

import com.travel.common.Result;
import com.travel.location.client.AmapGeocodeClient;
import com.travel.location.dto.GeoPointVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "位置服务")
@Validated
@RestController
@RequestMapping("/api/location")
@RequiredArgsConstructor
public class LocationController {

    private final AmapGeocodeClient geocodeClient;

    @Operation(summary = "地址解析为经纬度（高德地理编码，杭州范围）")
    @GetMapping("/geocode")
    public Result<GeoPointVO> geocode(
            @RequestParam
            @NotBlank(message = "地址不能为空")
            @Size(max = 100, message = "地址最多 100 个字符") String address) {
        return Result.ok(geocodeClient.geocode(address.trim()));
    }
}
