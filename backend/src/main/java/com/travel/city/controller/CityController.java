package com.travel.city.controller;

import com.travel.common.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "城市与区县")
@RestController
@RequestMapping("/api/city")
@RequiredArgsConstructor
public class CityController {

    private final JdbcTemplate jdbcTemplate;

    @Operation(summary = "区县列表，附 POI 数量")
    @GetMapping("/districts")
    public Result<List<Map<String, Object>>> districts() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT b.adcode       AS adcode,
                       b.name         AS name,
                       b.city_adcode  AS cityAdcode,
                       COUNT(p.id)    AS poiCount
                FROM district_bbox b
                LEFT JOIN poi p ON p.adcode = b.adcode AND p.status = 1
                GROUP BY b.adcode, b.name, b.city_adcode
                ORDER BY poiCount DESC
                """);
        return Result.ok(rows);
    }
}
