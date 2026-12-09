package com.travel.trade.payment.controller;

import com.travel.common.Result;
import com.travel.security.LoginUser;
import com.travel.trade.payment.dto.PaymentCallbackRequest;
import com.travel.trade.payment.dto.PaymentCreateVO;
import com.travel.trade.payment.dto.PaymentStatusVO;
import com.travel.trade.payment.service.PaymentService;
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

@Tag(name = "支付")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    @Operation(summary = "发起支付，返回收银台参数")
    @PostMapping("/orders/{orderNo}/pay")
    public Result<PaymentCreateVO> pay(@PathVariable String orderNo,
                                       @AuthenticationPrincipal LoginUser user) {
        return Result.ok(paymentService.createPayment(orderNo, user.id()));
    }

    @Operation(summary = "支付单状态查询（支付结果以服务端为准）")
    @GetMapping("/payments/{paymentNo}")
    public Result<PaymentStatusVO> status(@PathVariable String paymentNo,
                                          @AuthenticationPrincipal LoginUser user) {
        return Result.ok(paymentService.status(paymentNo, user.id()));
    }

    @Operation(summary = "Mock 收银台：模拟用户完成支付")
    @PostMapping("/payments/mock/{paymentNo}/success")
    public Result<String> mockSuccess(@PathVariable String paymentNo,
                                      @AuthenticationPrincipal LoginUser user) {
        paymentService.mockSuccess(paymentNo, user.id());
        return Result.ok("success");
    }

    @Operation(summary = "支付回调（Mock JSON）")
    @PostMapping("/payments/callback/{channel}")
    public Result<String> callback(@PathVariable String channel,
                                   @Valid @RequestBody PaymentCallbackRequest request) {
        paymentService.handleCallback(channel, request);
        return Result.ok("success");
    }
}
