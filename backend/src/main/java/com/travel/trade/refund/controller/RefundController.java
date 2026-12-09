package com.travel.trade.refund.controller;

import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.trade.refund.dto.RefundApplyRequest;
import com.travel.trade.refund.dto.RefundDetailVO;
import com.travel.trade.refund.service.RefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "退款")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RefundController {

    private final RefundService refundService;

    @Operation(summary = "申请退款（金额为空时全额退款）")
    @PostMapping("/orders/{orderNo}/refund")
    public Result<RefundDetailVO> apply(@PathVariable String orderNo,
                                        @Valid @RequestBody(required = false) RefundApplyRequest request,
                                        @AuthenticationPrincipal LoginUser user) {
        RefundApplyRequest safeRequest = request == null ? new RefundApplyRequest() : request;
        return Result.ok(refundService.apply(orderNo, user.id(), safeRequest));
    }

    @Operation(summary = "退款详情（仅本人）")
    @GetMapping("/refunds/{refundNo}")
    public Result<RefundDetailVO> detail(@PathVariable String refundNo,
                                         @AuthenticationPrincipal LoginUser user) {
        return Result.ok(refundService.detail(refundNo, user.id()));
    }
}
