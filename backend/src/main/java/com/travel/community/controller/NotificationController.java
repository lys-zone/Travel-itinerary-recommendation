package com.travel.community.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.community.dto.NotificationVO;
import com.travel.community.service.NotificationService;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站内通知：目前只有评论通知，全部接口需要登录。
 */
@Tag(name = "社区通知")
@Validated
@RestController
@RequestMapping("/api/community/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    @Operation(summary = "通知列表（可按未读过滤）")
    @GetMapping
    public Result<PageData<NotificationVO>> list(
            @AuthenticationPrincipal LoginUser user,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return Result.ok(notificationService.list(user.id(), page, size, unreadOnly));
    }

    @Operation(summary = "未读通知数")
    @GetMapping("/unread-count")
    public Result<Long> unreadCount(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(notificationService.unreadCount(user.id()));
    }

    @Operation(summary = "标记单条已读")
    @PostMapping("/{id}/read")
    public Result<Void> markRead(@PathVariable Long id,
                                 @AuthenticationPrincipal LoginUser user) {
        notificationService.markRead(id, user.id());
        return Result.ok(null);
    }

    @Operation(summary = "全部标记已读")
    @PostMapping("/read-all")
    public Result<Void> markAllRead(@AuthenticationPrincipal LoginUser user) {
        notificationService.markAllRead(user.id());
        return Result.ok(null);
    }
}
