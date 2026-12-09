package com.travel.trade.payment.service;

import com.travel.trade.payment.event.MockPaymentCreatedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Mock 自动支付成功：事务提交后异步模拟一次渠道回调。
 * <p>
 * 仍然走完整的回调日志、金额校验与幂等流程，不直接修改订单状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MockPaymentAutoSuccessListener {

    private final PaymentService paymentService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCreated(MockPaymentCreatedEvent event) {
        try {
            paymentService.handleMockSuccessInternal(event.paymentNo());
        } catch (Exception e) {
            log.warn("Mock 自动支付失败：paymentNo={}, error={}", event.paymentNo(), e.getMessage());
        }
    }
}
