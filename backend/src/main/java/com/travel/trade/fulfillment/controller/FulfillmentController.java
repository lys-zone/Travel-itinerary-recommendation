package com.travel.trade.fulfillment.controller;

import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.trade.fulfillment.dto.EntitlementVO;
import com.travel.trade.fulfillment.dto.TicketCodeVO;
import com.travel.trade.fulfillment.service.FulfillmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户侧履约结果：权益与核销码，均只返回当前登录用户的数据。
 */
@Tag(name = "履约-权益与核销码")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class FulfillmentController {

    private final FulfillmentService fulfillmentService;

    @Operation(summary = "我的权益")
    @GetMapping("/entitlements")
    public Result<List<EntitlementVO>> entitlements(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(fulfillmentService.listEntitlements(user.id()));
    }

    @Operation(summary = "我的核销码，可按状态过滤")
    @GetMapping("/tickets")
    public Result<List<TicketCodeVO>> tickets(
            @RequestParam(required = false) String status,
            @AuthenticationPrincipal LoginUser user) {
        return Result.ok(fulfillmentService.listTickets(user.id(), status));
    }
}
