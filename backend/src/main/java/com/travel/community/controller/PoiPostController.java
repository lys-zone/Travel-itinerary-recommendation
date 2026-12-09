package com.travel.community.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.community.dto.PostSummaryVO;
import com.travel.community.service.PostService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * POI 详情页的「相关游记」，与 PoiController 分开以避免 POI 模块反向依赖社区模块。
 */
@Tag(name = "社区帖子")
@Validated
@RestController
@RequestMapping("/api/poi")
@RequiredArgsConstructor
public class PoiPostController {

    private final PostService postService;

    @Operation(summary = "POI 相关游记（按关联关系分页）")
    @GetMapping("/{poiId}/posts")
    public Result<PageData<PostSummaryVO>> posts(
            @PathVariable Long poiId,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size) {
        return Result.ok(postService.listByPoi(poiId, page, size));
    }
}
