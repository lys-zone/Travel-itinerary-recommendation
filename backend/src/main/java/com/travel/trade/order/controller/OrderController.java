package com.travel.trade.order.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.trade.order.dto.OrderBatchCreateRequest;
import com.travel.trade.order.dto.OrderCreateRequest;
import com.travel.trade.order.dto.OrderCreateVO;
import com.travel.trade.order.dto.OrderDetailVO;
import com.travel.trade.order.dto.OrderSummaryVO;
import com.travel.trade.order.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "订单")
@Validated
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    @Operation(summary = "创建订单（金额由服务端按 SKU 重新计算）")
    @PostMapping
    public Result<OrderCreateVO> create(@AuthenticationPrincipal LoginUser user,
                                        @Valid @RequestBody OrderCreateRequest request) {
        return Result.ok(orderService.create(request, user.id()));
    }

    @Operation(summary = "多明细下单（整单一个事务，任一明细失败全部回滚）")
    @PostMapping("/batch")
    public Result<OrderCreateVO> createBatch(@AuthenticationPrincipal LoginUser user,
                                             @Valid @RequestBody OrderBatchCreateRequest request) {
        return Result.ok(orderService.createBatch(request, user.id()));
    }

    @Operation(summary = "我的订单列表")
    @GetMapping
    public Result<PageData<OrderSummaryVO>> list(
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size,
            @RequestParam(required = false)
            @Pattern(regexp = "PENDING_PAY|PAID|FULFILLING|COMPLETED|CANCELLED|CLOSED|REFUNDING|REFUNDED",
                    message = "订单状态不合法") String status,
            @AuthenticationPrincipal LoginUser user) {
        return Result.ok(orderService.list(page, size, status, user.id()));
    }

    @Operation(summary = "订单详情（仅本人）")
    @GetMapping("/{orderNo}")
    public Result<OrderDetailVO> detail(@PathVariable String orderNo,
                                        @AuthenticationPrincipal LoginUser user) {
        return Result.ok(orderService.detail(orderNo, user.id()));
    }

    @Operation(summary = "取消待支付订单（释放库存）")
    @PostMapping("/{orderNo}/cancel")
    public Result<Void> cancel(@PathVariable String orderNo,
                               @AuthenticationPrincipal LoginUser user) {
        orderService.cancel(orderNo, user.id());
        return Result.ok(null);
    }
}
