package com.travel.community.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.community.dto.LikeStateVO;
import com.travel.community.dto.PostDetailVO;
import com.travel.community.dto.PostSaveRequest;
import com.travel.community.dto.PostSummaryVO;
import com.travel.community.service.PostService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "社区帖子")
@Validated
@RestController
@RequestMapping("/api/community/posts")
@RequiredArgsConstructor
public class PostController {

    private final PostService postService;

    @Operation(summary = "帖子列表（支持最新/热门排序、关键词、按 POI 过滤）")
    @GetMapping
    public Result<PageData<PostSummaryVO>> list(
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size,
            @RequestParam(required = false)
            @Pattern(regexp = "latest|hot", message = "排序仅支持 latest 或 hot") String sort,
            @RequestParam(required = false)
            @Size(max = 50, message = "关键词不能超过 50 字") String keyword,
            @RequestParam(required = false) Long poiId) {
        return Result.ok(postService.list(page, size, sort, keyword, poiId));
    }

    @Operation(summary = "帖子详情（登录时返回是否已点赞）")
    @GetMapping("/{id}")
    public Result<PostDetailVO> detail(@PathVariable Long id,
                                       @AuthenticationPrincipal LoginUser user) {
        return Result.ok(postService.detail(id, user == null ? null : user.id()));
    }

    @Operation(summary = "发帖")
    @PostMapping
    public Result<Long> create(@AuthenticationPrincipal LoginUser user,
                               @Valid @RequestBody PostSaveRequest request) {
        return Result.ok(postService.create(request, user.id()));
    }

    @Operation(summary = "编辑帖子（仅作者）")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id,
                               @AuthenticationPrincipal LoginUser user,
                               @Valid @RequestBody PostSaveRequest request) {
        postService.update(id, request, user.id());
        return Result.ok(null);
    }

    @Operation(summary = "删除帖子（仅作者，软删除）")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id,
                               @AuthenticationPrincipal LoginUser user) {
        postService.delete(id, user.id());
        return Result.ok(null);
    }

    @Operation(summary = "点赞帖子（幂等，重复点赞不重复计数）")
    @PostMapping("/{id}/like")
    public Result<LikeStateVO> like(@PathVariable Long id,
                                    @AuthenticationPrincipal LoginUser user) {
        return Result.ok(postService.like(id, user.id()));
    }

    @Operation(summary = "取消点赞（幂等）")
    @DeleteMapping("/{id}/like")
    public Result<LikeStateVO> unlike(@PathVariable Long id,
                                      @AuthenticationPrincipal LoginUser user) {
        return Result.ok(postService.unlike(id, user.id()));
    }
}
