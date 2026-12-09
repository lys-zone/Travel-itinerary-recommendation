package com.travel.trade.refund.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.community.entity.Notification;
import com.travel.mq.PaymentNotifyMessage;
import com.travel.mq.PaymentNotifyPublisher;
import com.travel.mq.RefundEventPublisher;
import com.travel.mq.RefundSuccessMessage;
import com.travel.trade.fulfillment.mapper.TicketCodeMapper;
import com.travel.trade.fulfillment.service.FulfillmentService;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderStatusLog;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderStatusLogMapper;
import com.travel.trade.order.service.OrderStockService;
import com.travel.trade.payment.entity.PaymentOrder;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import com.travel.trade.refund.dto.RefundApplyRequest;
import com.travel.trade.refund.dto.RefundDetailVO;
import com.travel.trade.refund.entity.RefundOrder;
import com.travel.trade.refund.mapper.RefundOrderMapper;
import com.travel.trade.telemetry.TradeTelemetry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 退款申请、详情与 Mock 退款执行。
 * <p>
 * 通过支付单行锁 + 订单状态条件更新保证同一支付单只产生一笔退款；
 * 退款成功后订单流转 REFUNDED，并回收权益、作废未使用的核销码。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

    private static final String CHANNEL_MOCK = "MOCK";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_REFUNDING = "REFUNDING";
    private static final String STATUS_REFUNDED = "REFUNDED";
    private static final List<String> REFUNDABLE_STATUSES = List.of("PAID", "FULFILLING", "COMPLETED");
    private static final DateTimeFormatter REFUND_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final OrderInfoMapper orderInfoMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final FulfillmentService fulfillmentService;
    private final TicketCodeMapper ticketCodeMapper;
    private final OrderStockService orderStockService;
    private final RefundEventPublisher refundEventPublisher;
    private final PaymentNotifyPublisher paymentNotifyPublisher;
    private final TradeTelemetry tradeTelemetry;

    /**
     * 申请退款并同步执行 Mock 退款。
     */
    @Transactional
    public RefundDetailVO apply(String orderNo, Long userId, RefundApplyRequest request) {
        OrderInfo snapshot = orderInfoMapper.selectOne(new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getOrderNo, orderNo)
                .eq(OrderInfo::getUserId, userId));
        if (snapshot == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (!REFUNDABLE_STATUSES.contains(snapshot.getStatus())) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED,
                    STATUS_REFUNDING.equals(snapshot.getStatus()) || STATUS_REFUNDED.equals(snapshot.getStatus())
                            ? "订单已退款或正在退款" : "当前订单状态不允许退款");
        }

        PaymentOrder payment = paymentOrderMapper.selectOne(new LambdaQueryWrapper<PaymentOrder>()
                .eq(PaymentOrder::getOrderId, snapshot.getId())
                .eq(PaymentOrder::getStatus, STATUS_SUCCESS)
                .orderByDesc(PaymentOrder::getId)
                .last("LIMIT 1"));
        if (payment == null) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND, "订单没有可退款的支付记录");
        }

        // 先锁支付单再锁订单，与支付回调的更新顺序保持一致
        paymentOrderMapper.selectByIdForUpdate(payment.getId());
        OrderInfo order = orderInfoMapper.selectByIdForUpdate(snapshot.getId());
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (!REFUNDABLE_STATUSES.contains(order.getStatus())) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED,
                    STATUS_REFUNDING.equals(order.getStatus()) || STATUS_REFUNDED.equals(order.getStatus())
                            ? "订单已退款或正在退款" : "当前订单状态不允许退款");
        }
        if (!CHANNEL_MOCK.equals(payment.getChannel())) {
            throw new BizException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "当前仅支持 Mock 渠道退款");
        }
        if (refundOrderMapper.countActiveByPayment(payment.getId()) > 0) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "该支付单已申请退款");
        }
        // 门票一旦核销即视为已消费，不再支持退款
        if (ticketCodeMapper.countUsedByOrderId(order.getId()) > 0) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED, "门票已核销，不支持退款");
        }

        long refunded = refundOrderMapper.sumRefunded(order.getId());
        long refundable = order.getPayAmountCent() - refunded;
        // 当前只支持全额退款，不使用前端传入金额
        long amount = refundable;
        if (amount <= 0) {
            throw new BizException(ErrorCode.REFUND_AMOUNT_INVALID, "订单已无可退金额");
        }

        if (orderInfoMapper.markRefunding(order.getId()) == 0) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
        }
        String reason = StringUtils.hasText(request.getReason())
                ? request.getReason().trim() : "用户申请退款";
        writeStatusLog(order.getId(), order.getStatus(), STATUS_REFUNDING,
                "USER", userId, "申请退款：" + reason);

        RefundOrder refund = new RefundOrder();
        refund.setRefundNo(generateRefundNo());
        refund.setOrderId(order.getId());
        refund.setPaymentId(payment.getId());
        refund.setUserId(userId);
        refund.setAmountCent(amount);
        refund.setReason(reason);
        refund.setStatus("APPLIED");
        refundOrderMapper.insert(refund);

        executeMockRefund(refund, order);
        return toVO(refund, order.getOrderNo());
    }

    public RefundDetailVO detail(String refundNo, Long userId) {
        RefundOrder refund = refundOrderMapper.selectOne(new LambdaQueryWrapper<RefundOrder>()
                .eq(RefundOrder::getRefundNo, refundNo));
        // 不区分不存在与归属错误，避免泄露他人退款单
        if (refund == null || !Objects.equals(refund.getUserId(), userId)) {
            throw new BizException(ErrorCode.REFUND_NOT_FOUND);
        }
        OrderInfo order = orderInfoMapper.selectById(refund.getOrderId());
        return toVO(refund, order == null ? null : order.getOrderNo());
    }

    /**
     * Mock 渠道即时退款成功：条件更新退款单、订单，回收权益并发布 refund.success。
     */
    private void executeMockRefund(RefundOrder refund, OrderInfo order) {
        LocalDateTime now = LocalDateTime.now();
        String thirdRefundNo = "MOCK-REFUND-" + refund.getRefundNo();
        if (refundOrderMapper.markSuccess(refund.getId(), thirdRefundNo, now) == 0) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED, "退款单状态已变化");
        }
        if (orderInfoMapper.markRefunded(order.getId()) == 0) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED, "订单状态已变化");
        }
        fulfillmentService.revokeByOrder(order.getId());
        // 并发核销兜底：作废未使用核销码后仍有已使用门票，则整笔退款回滚
        if (ticketCodeMapper.countUsedByOrderId(order.getId()) > 0) {
            throw new BizException(ErrorCode.REFUND_NOT_ALLOWED, "门票已核销，不支持退款");
        }
        // 退款成功释放订单占用库存；虚拟权益内部跳过，幂等由订单状态条件更新保证
        orderStockService.release(order.getId());
        writeStatusLog(order.getId(), STATUS_REFUNDING, STATUS_REFUNDED,
                "SYSTEM", null, "退款成功：" + refund.getRefundNo());

        refund.setStatus(STATUS_SUCCESS);
        refund.setThirdRefundNo(thirdRefundNo);
        refund.setRefundedAt(now);

        RefundSuccessMessage message = new RefundSuccessMessage(refund.getRefundNo(), order.getOrderNo(),
                order.getId(), refund.getUserId(), refund.getAmountCent());
        runAfterCommit(() -> {
            if (!refundEventPublisher.publishSuccess(message)) {
                log.warn("退款成功消息投递失败，状态已落库：refundNo={}", refund.getRefundNo());
            }
            paymentNotifyPublisher.publish(new PaymentNotifyMessage(order.getUserId(),
                    Notification.TYPE_REFUND, "ORDER", order.getId(),
                    "退款成功：订单 " + order.getOrderNo() + " 已退款 " + refund.getAmountCent() + " 分"));
            tradeTelemetry.refund(order.getUserId(), order.getOrderNo(),
                    refund.getAmountCent(), refund.getRefundNo());
        });
    }

    private RefundDetailVO toVO(RefundOrder refund, String orderNo) {
        RefundDetailVO vo = new RefundDetailVO();
        vo.setRefundNo(refund.getRefundNo());
        vo.setOrderNo(orderNo);
        vo.setAmountCent(refund.getAmountCent());
        vo.setReason(refund.getReason());
        vo.setStatus(refund.getStatus());
        vo.setThirdRefundNo(refund.getThirdRefundNo());
        vo.setRefundedAt(refund.getRefundedAt());
        vo.setCreatedAt(refund.getCreatedAt());
        return vo;
    }

    private void writeStatusLog(Long orderId, String fromStatus, String toStatus,
                                String operatorType, Long operatorId, String remark) {
        OrderStatusLog statusLog = new OrderStatusLog();
        statusLog.setOrderId(orderId);
        statusLog.setFromStatus(fromStatus);
        statusLog.setToStatus(toStatus);
        statusLog.setOperatorType(operatorType);
        statusLog.setOperatorId(operatorId);
        statusLog.setRemark(remark);
        orderStatusLogMapper.insert(statusLog);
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

    private static String generateRefundNo() {
        return "R" + REFUND_NO_TIME.format(LocalDateTime.now())
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
