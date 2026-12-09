package com.travel.trade.payment.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.community.entity.Notification;
import com.travel.community.service.NotificationService;
import com.travel.mq.PaymentEventPublisher;
import com.travel.mq.PaymentNotifyMessage;
import com.travel.mq.PaymentNotifyPublisher;
import com.travel.mq.PaymentSuccessMessage;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderStatusLog;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderStatusLogMapper;
import com.travel.trade.fulfillment.service.FulfillmentService;
import com.travel.trade.payment.entity.PaymentCallbackLog;
import com.travel.trade.payment.entity.PaymentOrder;
import com.travel.trade.payment.mapper.PaymentCallbackLogMapper;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import com.travel.trade.telemetry.TradeTelemetry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;

/**
 * 支付成功落库。
 * <p>
 * 支付单与订单都使用条件更新：并发回调只有一个能把支付单置为 SUCCESS，
 * 订单也只有 PENDING_PAY 才能流转到 PAID；消息在事务提交后投递。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentSuccessProcessor {

    private final PaymentOrderMapper paymentOrderMapper;
    private final OrderInfoMapper orderInfoMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final PaymentCallbackLogMapper callbackLogMapper;
    private final PaymentEventPublisher paymentEventPublisher;
    private final PaymentNotifyPublisher paymentNotifyPublisher;
    private final TradeTelemetry tradeTelemetry;
    private final FulfillmentService fulfillmentService;
    private final NotificationService notificationService;

    @Transactional
    public boolean process(PaymentOrder payment, Long callbackLogId, String thirdTradeNo) {
        LocalDateTime now = LocalDateTime.now();
        if (paymentOrderMapper.markSuccess(payment.getId(), thirdTradeNo, now) == 0) {
            markLog(callbackLogId, "DUPLICATE");
            return false;
        }

        if (orderInfoMapper.markPaid(payment.getOrderId(), now) == 0) {
            // 支付成功但订单已被取消/关闭，保留支付记录供退款或人工处理
            markLog(callbackLogId, "ORDER_STATUS_INVALID");
            return true;
        }

        OrderInfo order = orderInfoMapper.selectById(payment.getOrderId());
        OrderStatusLog statusLog = new OrderStatusLog();
        statusLog.setOrderId(order.getId());
        statusLog.setFromStatus("PENDING_PAY");
        statusLog.setToStatus("PAID");
        statusLog.setOperatorType("CHANNEL");
        statusLog.setOperatorId(payment.getUserId());
        statusLog.setRemark("支付成功：" + payment.getPaymentNo());
        orderStatusLogMapper.insert(statusLog);

        markLog(callbackLogId, "SUCCESS");

        PaymentSuccessMessage message = new PaymentSuccessMessage(order.getOrderNo(),
                payment.getPaymentNo(), order.getId(), payment.getUserId(), payment.getAmountCent());
        PaymentNotifyMessage notifyMessage = new PaymentNotifyMessage(order.getUserId(),
                Notification.TYPE_PAYMENT, "ORDER", order.getId(),
                "支付成功：订单 " + order.getOrderNo() + " 实付 " + payment.getAmountCent() + " 分");
        runAfterCommit(() -> {
            if (!paymentEventPublisher.publishSuccess(message)) {
                // MQ 不可用时降级为本地履约，保证支付主链路闭环
                log.warn("支付成功消息投递失败，降级本地履约：paymentNo={}", payment.getPaymentNo());
                try {
                    fulfillmentService.fulfill(message);
                } catch (Exception e) {
                    log.warn("本地履约失败，等待人工补偿：paymentNo={}, error={}",
                            payment.getPaymentNo(), e.getMessage());
                }
            }
            if (!paymentNotifyPublisher.publish(notifyMessage)) {
                notificationService.saveOnce(notifyMessage.userId(), notifyMessage.type(),
                        notifyMessage.targetType(), notifyMessage.targetId(), notifyMessage.content());
            }
            tradeTelemetry.paySuccess(order.getUserId(), order.getOrderNo(), payment.getAmountCent());
        });
        return true;
    }

    private void markLog(Long callbackLogId, String result) {
        callbackLogMapper.update(null, new LambdaUpdateWrapper<PaymentCallbackLog>()
                .eq(PaymentCallbackLog::getId, callbackLogId)
                .set(PaymentCallbackLog::getProcessResult, result));
    }

    private void runAfterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
