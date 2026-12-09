package com.travel.trade.admin;

import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.trade.fulfillment.dto.TicketCodeVO;
import com.travel.trade.fulfillment.service.FulfillmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端核销。鉴权由 SecurityConfig 统一拦截：/api/admin/** 需要 ROLE_ADMIN。
 */
@Tag(name = "管理端-核销")
@RestController
@RequestMapping("/api/admin/tickets")
@RequiredArgsConstructor
public class AdminTicketController {

    private final FulfillmentService fulfillmentService;

    @Operation(summary = "核销门票/套餐码（重复核销返回 409）")
    @PostMapping("/{code}/verify")
    public Result<TicketCodeVO> verify(@PathVariable String code,
                                       @AuthenticationPrincipal LoginUser user) {
        return Result.ok(fulfillmentService.verify(code, user.id()));
    }
}
