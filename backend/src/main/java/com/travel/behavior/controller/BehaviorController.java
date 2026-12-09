package com.travel.behavior.controller;

import com.travel.behavior.dto.BehaviorEventRequest;
import com.travel.common.Result;
import com.travel.mq.BehaviorEventPublisher;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "行为埋点")
@Validated
@RestController
@RequestMapping("/api/behavior")
@RequiredArgsConstructor
public class BehaviorController {

    private final BehaviorEventPublisher behaviorEventPublisher;

    @Operation(summary = "上报行为事件（曝光/点击/浏览详情/收藏/取消收藏/评分/加入或移出行程）")
    @PostMapping("/event")
    public Result<Void> event(@AuthenticationPrincipal LoginUser user,
                              @Valid @RequestBody BehaviorEventRequest request) {
        behaviorEventPublisher.publish(request, user.id());
        return Result.ok(null);
    }

    /**
     * 批量上报，用于列表曝光：一屏 9-12 条只发一个请求，避免逐条 POST。
     * 逐条复用单条接口的校验规则（元素级 @Valid），上限 50 条。
     */
    @Operation(summary = "批量上报行为事件（曝光等，一次最多 50 条）")
    @PostMapping("/events")
    public Result<Void> events(@AuthenticationPrincipal LoginUser user,
                               @RequestBody
                               @NotEmpty(message = "事件列表不能为空")
                               @Size(max = 50, message = "一次最多上报 50 条")
                               List<@Valid BehaviorEventRequest> events) {
        behaviorEventPublisher.publishAll(events, user.id());
        return Result.ok(null);
    }
}
