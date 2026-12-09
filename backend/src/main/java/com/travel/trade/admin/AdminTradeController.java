package com.travel.trade.admin;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.trade.admin.dto.AdminOrderVO;
import com.travel.trade.admin.dto.AdminPaymentVO;
import com.travel.trade.admin.dto.AdminRefundVO;
import com.travel.trade.admin.dto.AdminTicketVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端交易查询（只读）。
 * <p>
 * 鉴权由 SecurityConfig 统一拦截：/api/admin/** 需要 ROLE_ADMIN，
 * 普通用户访问返回 403（11002）。
 */
@Tag(name = "管理端-交易查询")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminTradeController {

    private final AdminTradeService adminTradeService;

    @Operation(summary = "订单列表，可按状态与订单号筛选")
    @GetMapping("/orders")
    public Result<PageData<AdminOrderVO>> orders(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        return Result.ok(adminTradeService.listOrders(page, size, status, keyword));
    }

    @Operation(summary = "支付单列表，可按状态与支付单号筛选")
    @GetMapping("/payments")
    public Result<PageData<AdminPaymentVO>> payments(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        return Result.ok(adminTradeService.listPayments(page, size, status, keyword));
    }

    @Operation(summary = "退款单列表，可按状态与退款单号筛选")
    @GetMapping("/refunds")
    public Result<PageData<AdminRefundVO>> refunds(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        return Result.ok(adminTradeService.listRefunds(page, size, status, keyword));
    }

    @Operation(summary = "核销码列表，可按状态、码值筛选")
    @GetMapping("/tickets")
    public Result<PageData<AdminTicketVO>> tickets(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String code) {
        return Result.ok(adminTradeService.listTickets(page, size, status, keyword, code));
    }
}
