package com.travel.rec.controller;

import com.travel.common.Result;
import com.travel.rec.dto.RecHomeVO;
import com.travel.rec.service.RecommendationService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

@Tag(name = "首页推荐")
@Validated
@RestController
@RequestMapping("/api/rec")
@RequiredArgsConstructor
public class RecController {

    private final RecommendationService recommendationService;

    @Operation(summary = "首页推荐（游客可用；登录后按兴趣画像个性化）")
    @GetMapping("/home")
    public Result<RecHomeVO> home(@AuthenticationPrincipal LoginUser user,
                                  @RequestParam
                                  @DecimalMin(value = "-180", message = "经度范围 -180 ~ 180")
                                  @DecimalMax(value = "180", message = "经度范围 -180 ~ 180") BigDecimal lng,
                                  @RequestParam
                                  @DecimalMin(value = "-90", message = "纬度范围 -90 ~ 90")
                                  @DecimalMax(value = "90", message = "纬度范围 -90 ~ 90") BigDecimal lat,
                                  @RequestParam(required = false)
                                  @Min(value = 1, message = "数量至少为 1")
                                  @Max(value = 30, message = "数量最多为 30") Integer limit,
                                  @RequestParam(required = false) Boolean openNow,
                                  @RequestParam(required = false)
                                  @Size(max = 64, message = "类别名称过长") String category,
                                  @RequestParam(required = false)
                                  @DecimalMin(value = "0", message = "预算不能为负")
                                  @DecimalMax(value = "100000", message = "预算过大") Double budgetAmount,
                                  @RequestParam(required = false)
                                  @Size(max = 300, message = "排除数量最多 300 个") List<Long> exclude) {
        return Result.ok(recommendationService.home(
                user == null ? null : user.id(), lng, lat, limit,
                Boolean.TRUE.equals(openNow), budgetAmount, exclude, category));
    }
}
