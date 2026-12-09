package com.travel.trade.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.config.PaymentProperties;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.payment.dto.PaymentCallbackRequest;
import com.travel.trade.payment.dto.PaymentCreateVO;
import com.travel.trade.payment.dto.PaymentStatusVO;
import com.travel.trade.payment.entity.PaymentCallbackLog;
import com.travel.trade.payment.entity.PaymentOrder;
import com.travel.trade.payment.event.MockPaymentCreatedEvent;
import com.travel.trade.payment.gateway.PaymentGateway;
import com.travel.trade.payment.mapper.PaymentCallbackLogMapper;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 支付单创建、查询与回调处理。
 * <p>
 * 回调路径统一为：先落回调日志（唯一键幂等），再校验金额，最后条件更新支付单与订单。
 * 验签/金额失败时异常抛出，但回调日志已先落库，便于追溯。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final String CHANNEL_MOCK = "MOCK";
    private static final String STATUS_PENDING_PAY = "PENDING_PAY";
    private static final String STATUS_INIT = "INIT";
    private static final String LOG_PENDING = "PENDING";
    private static final String LOG_AMOUNT_MISMATCH = "AMOUNT_MISMATCH";
    private static final DateTimeFormatter PAYMENT_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final PaymentOrderMapper paymentOrderMapper;
    private final PaymentCallbackLogMapper callbackLogMapper;
    private final OrderInfoMapper orderInfoMapper;
    private final PaymentSuccessProcessor successProcessor;
    private final PaymentProperties paymentProperties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final List<PaymentGateway> gateways;

    private final PaymentLogMasker logMasker;

    @Transactional
    public PaymentCreateVO createPayment(String orderNo, Long userId) {
        String channel = supportedChannel();
        PaymentGateway gateway = requireGateway(channel);
        OrderInfo order = orderInfoMapper.selectForUpdate(orderNo, userId);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (!STATUS_PENDING_PAY.equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "只有待支付订单可以发起支付");
        }
        if (order.getPayExpireAt() != null && !order.getPayExpireAt().isAfter(LocalDateTime.now())) {
            throw new BizException(ErrorCode.ORDER_EXPIRED);
        }

        PaymentOrder active = paymentOrderMapper.selectOne(new LambdaQueryWrapper<PaymentOrder>()
                .eq(PaymentOrder::getOrderId, order.getId())
                .in(PaymentOrder::getStatus, List.of("INIT", "PAYING"))
                .orderByDesc(PaymentOrder::getId)
                .last("LIMIT 1"));
        if (active != null) {
            // 重新生成收银台参数，避免复用过期参数
            active.setPrepayParams(toJson(gateway.prepay(active, order)));
            paymentOrderMapper.updateById(active);
            return toCreateVO(active, order);
        }

        String paymentNo = generatePaymentNo();
        PaymentOrder payment = new PaymentOrder();
        payment.setPaymentNo(paymentNo);
        payment.setOrderId(order.getId());
        payment.setUserId(userId);
        payment.setChannel(channel);
        payment.setAmountCent(order.getPayAmountCent());
        payment.setStatus(STATUS_INIT);
        Map<String, Object> prepayParams = gateway.prepay(payment, order);
        payment.setPrepayParams(toJson(prepayParams));
        paymentOrderMapper.insert(payment);

        if (CHANNEL_MOCK.equals(channel) && paymentProperties.isMockAutoSuccess()) {
            eventPublisher.publishEvent(new MockPaymentCreatedEvent(paymentNo));
        }
        return new PaymentCreateVO(paymentNo, order.getOrderNo(), channel, payment.getAmountCent(),
                payment.getStatus(), prepayParams, order.getPayExpireAt());
    }

    public PaymentStatusVO status(String paymentNo, Long userId) {
        PaymentOrder payment = requireOwnedPayment(paymentNo, userId);
        OrderInfo order = orderInfoMapper.selectById(payment.getOrderId());
        PaymentStatusVO vo = new PaymentStatusVO();
        vo.setPaymentNo(payment.getPaymentNo());
        vo.setOrderNo(order == null ? null : order.getOrderNo());
        vo.setChannel(payment.getChannel());
        vo.setAmountCent(payment.getAmountCent());
        vo.setStatus(payment.getStatus());
        vo.setPaidAt(payment.getPaidAt());
        vo.setCreatedAt(payment.getCreatedAt());
        return vo;
    }

    /** Mock 收银台「我已支付」：仍需登录且只能操作自己的支付单 */
    public void mockSuccess(String paymentNo, Long userId) {
        PaymentOrder payment = requireOwnedPayment(paymentNo, userId);
        if (!CHANNEL_MOCK.equals(payment.getChannel())) {
            throw new BizException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE);
        }
        handleMockSuccessInternal(paymentNo);
    }

    /** 供自动支付监听器复用，不做用户归属校验 */
    public void handleMockSuccessInternal(String paymentNo) {
        PaymentOrder payment = findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND);
        }
        PaymentCallbackRequest request = new PaymentCallbackRequest();
        request.setPaymentNo(paymentNo);
        request.setAmountCent(payment.getAmountCent());
        request.setThirdTradeNo(CHANNEL_MOCK + "-" + paymentNo);
        handleCallback(CHANNEL_MOCK, request);
    }

    /**
     * 渠道回调统一入口，当前仅支持 MOCK。
     */
    public void handleCallback(String channel, PaymentCallbackRequest request) {
        String normalized = channel == null ? "" : channel.trim().toUpperCase(Locale.ROOT);
        if (!CHANNEL_MOCK.equals(normalized)) {
            throw new BizException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE);
        }
        PaymentOrder payment = findByPaymentNo(request.getPaymentNo());
        if (payment == null) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND);
        }
        if (!normalized.equals(payment.getChannel())) {
            throw new BizException(ErrorCode.CALLBACK_SIGNATURE_INVALID, "回调渠道与支付单不一致");
        }

        String thirdTradeNo = StringUtils.hasText(request.getThirdTradeNo())
                ? request.getThirdTradeNo().trim()
                : CHANNEL_MOCK + "-" + payment.getPaymentNo();

        Long callbackLogId;
        try {
            callbackLogId = insertCallbackLog(normalized, payment, thirdTradeNo, request);
        } catch (DuplicateKeyException e) {
            // 同一渠道流水号已处理过，直接按成功应答，保证重复回调幂等
            log.debug("重复支付回调，忽略：paymentNo={}, thirdTradeNo={}",
                    payment.getPaymentNo(), thirdTradeNo);
            return;
        }

        long callbackAmount = request.getAmountCent() == null
                ? payment.getAmountCent()
                : request.getAmountCent();
        if (callbackAmount != payment.getAmountCent()) {
            markLog(callbackLogId, LOG_AMOUNT_MISMATCH);
            throw new BizException(ErrorCode.INVALID_PARAM, "回调金额与支付单不一致");
        }
        successProcessor.process(payment, callbackLogId, thirdTradeNo);
    }

    private Long insertCallbackLog(String channel, PaymentOrder payment,
                                   String thirdTradeNo, PaymentCallbackRequest request) {
        return insertCallbackLog(channel, payment, thirdTradeNo,
                logMasker.maskBody(request), logMasker.maskSignature(CHANNEL_MOCK + "-SIGN"));
    }

    private Long insertCallbackLog(String channel, PaymentOrder payment, String thirdTradeNo,
                                   String rawBody, String signature) {
        PaymentCallbackLog callbackLog = new PaymentCallbackLog();
        callbackLog.setChannel(channel);
        callbackLog.setPaymentNo(payment.getPaymentNo());
        callbackLog.setThirdTradeNo(thirdTradeNo);
        callbackLog.setRawBody(rawBody);
        callbackLog.setSignature(signature);
        callbackLog.setVerifyResult(1);
        callbackLog.setProcessResult(LOG_PENDING);
        callbackLogMapper.insert(callbackLog);
        return callbackLog.getId();
    }

    private void markLog(Long callbackLogId, String result) {
        callbackLogMapper.update(null, new LambdaUpdateWrapper<PaymentCallbackLog>()
                .eq(PaymentCallbackLog::getId, callbackLogId)
                .set(PaymentCallbackLog::getProcessResult, result));
    }

    private PaymentOrder requireOwnedPayment(String paymentNo, Long userId) {
        PaymentOrder payment = findByPaymentNo(paymentNo);
        // 不区分不存在与归属错误，避免泄露他人支付单
        if (payment == null || !Objects.equals(payment.getUserId(), userId)) {
            throw new BizException(ErrorCode.PAYMENT_NOT_FOUND);
        }
        return payment;
    }

    private PaymentOrder findByPaymentNo(String paymentNo) {
        return paymentOrderMapper.selectOne(new LambdaQueryWrapper<PaymentOrder>()
                .eq(PaymentOrder::getPaymentNo, paymentNo));
    }

    private String supportedChannel() {
        String channel = StringUtils.hasText(paymentProperties.getChannel())
                ? paymentProperties.getChannel().trim().toUpperCase(Locale.ROOT)
                : CHANNEL_MOCK;
        requireGateway(channel);
        return channel;
    }

    private PaymentGateway requireGateway(String channel) {
        return gateways.stream()
                .filter(gateway -> gateway.channel().equals(channel))
                .filter(PaymentGateway::ready)
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE,
                        "支付渠道不可用或未配置：" + channel));
    }

    private PaymentCreateVO toCreateVO(PaymentOrder payment, OrderInfo order) {
        return new PaymentCreateVO(payment.getPaymentNo(), order.getOrderNo(), payment.getChannel(),
                payment.getAmountCent(), payment.getStatus(),
                parsePrepayParams(payment.getPrepayParams()), order.getPayExpireAt());
    }

    private Map<String, Object> parsePrepayParams(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            log.debug("收银台参数解析失败：{}", e.getMessage());
            return Map.of();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVER_ERROR, "支付参数序列化失败");
        }
    }

    private static String generatePaymentNo() {
        return "P" + PAYMENT_NO_TIME.format(LocalDateTime.now())
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
