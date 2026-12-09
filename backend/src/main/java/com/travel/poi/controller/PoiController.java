package com.travel.poi.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.poi.dto.PoiDetailVO;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiUserStateVO;
import com.travel.poi.dto.PoiVO;
import com.travel.poi.service.PoiService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "POI 检索")
@Validated
@RestController
@RequestMapping("/api/poi")
@RequiredArgsConstructor
public class PoiController {

    private final PoiService poiService;

    @Operation(summary = "搜索 POI（关键词 + 类别 + 空间范围）")
    @GetMapping("/search")
    public Result<PageData<PoiVO>> search(@Valid PoiSearchQuery query) {
        return Result.ok(poiService.search(query));
    }

    @Operation(summary = "POI 详情（含标签、图片、营业时间）")
    @GetMapping("/{id}")
    public Result<PoiDetailVO> detail(@PathVariable Long id) {
        return Result.ok(poiService.detail(id));
    }

    @Operation(summary = "当前用户对该 POI 的状态（是否收藏、我的评分，需登录）")
    @GetMapping("/{id}/state")
    public Result<PoiUserStateVO> state(@PathVariable Long id,
                                        @AuthenticationPrincipal LoginUser user) {
        return Result.ok(poiService.userState(id, user.id()));
    }

    @Operation(summary = "周边 POI")
    @GetMapping("/{id}/nearby")
    public Result<List<PoiVO>> nearby(@PathVariable Long id,
                                      @RequestParam(required = false)
                                      @Min(value = 100, message = "半径不能小于 100 米")
                                      @Max(value = 50000, message = "半径不能大于 50000 米") Integer radius,
                                      @RequestParam(required = false)
                                      @Min(value = 1, message = "数量至少为 1")
                                      @Max(value = 50, message = "数量最多为 50") Integer limit) {
        return Result.ok(poiService.nearby(id, radius, limit));
    }

    @Operation(summary = "类别统计（筛选项数据源）")
    @GetMapping("/categories")
    public Result<List<Map<String, Object>>> categories() {
        return Result.ok(poiService.categories());
    }
}
