package com.travel.community.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.community.dto.CommentCreateRequest;
import com.travel.community.dto.CommentVO;
import com.travel.community.service.CommentService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 帖子与 POI 共用一套评论接口，按路径区分目标类型。
 */
@Tag(name = "社区评论")
@Validated
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CommentController {

    private final CommentService commentService;

    @Operation(summary = "帖子评论列表（一级评论分页，回复随主评论返回）")
    @GetMapping("/community/posts/{postId}/comments")
    public Result<PageData<CommentVO>> listForPost(
            @PathVariable Long postId,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size) {
        return Result.ok(commentService.listForPost(postId, page, size));
    }

    @Operation(summary = "发表帖子评论 / 回复")
    @PostMapping("/community/posts/{postId}/comments")
    public Result<Long> createForPost(@PathVariable Long postId,
                                      @AuthenticationPrincipal LoginUser user,
                                      @Valid @RequestBody CommentCreateRequest request) {
        return Result.ok(commentService.createForPost(postId, request, user.id()));
    }

    @Operation(summary = "POI 评论列表（一级评论分页，回复随主评论返回）")
    @GetMapping("/poi/{poiId}/comments")
    public Result<PageData<CommentVO>> listForPoi(
            @PathVariable Long poiId,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size) {
        return Result.ok(commentService.listForPoi(poiId, page, size));
    }

    @Operation(summary = "发表 POI 评论 / 回复")
    @PostMapping("/poi/{poiId}/comments")
    public Result<Long> createForPoi(@PathVariable Long poiId,
                                     @AuthenticationPrincipal LoginUser user,
                                     @Valid @RequestBody CommentCreateRequest request) {
        return Result.ok(commentService.createForPoi(poiId, request, user.id()));
    }

    @Operation(summary = "删除评论（评论作者；帖子评论额外允许帖子作者）")
    @DeleteMapping("/comments/{id}")
    public Result<Void> delete(@PathVariable Long id,
                               @AuthenticationPrincipal LoginUser user) {
        commentService.delete(id, user.id());
        return Result.ok(null);
    }
}
