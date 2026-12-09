package com.travel.trade.reconcile.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.payment.entity.PaymentOrder;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import com.travel.trade.reconcile.dto.ReconciliationBatchVO;
import com.travel.trade.reconcile.dto.ReconciliationDiffVO;
import com.travel.trade.reconcile.entity.ReconciliationBatch;
import com.travel.trade.reconcile.entity.ReconciliationDiff;
import com.travel.trade.reconcile.mapper.ReconciliationBatchMapper;
import com.travel.trade.reconcile.mapper.ReconciliationDiffMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 日对账。
 * <p>
 * Mock 渠道没有外部账单，渠道账单取本地成功支付单，因此笔数与金额天然一致；
 * 对账额外校验支付单与订单的一致性，用于发现“支付成功但订单未正确流转/金额不一致”等落库异常。
 * 接入真实渠道后，只需把渠道账单来源替换为下载的日账单，比对逻辑不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconciliationService {

    private static final String CHANNEL_MOCK = "MOCK";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final List<String> CONSISTENT_ORDER_STATUSES =
            List.of("PAID", "FULFILLING", "COMPLETED", "REFUNDING", "REFUNDED");

    private final PaymentOrderMapper paymentOrderMapper;
    private final OrderInfoMapper orderInfoMapper;
    private final ReconciliationBatchMapper batchMapper;
    private final ReconciliationDiffMapper diffMapper;

    @Transactional
    public ReconciliationBatchVO run(LocalDate billDate, String channel) {
        LocalDate date = billDate == null ? LocalDate.now() : billDate;
        String safeChannel = StringUtils.hasText(channel)
                ? channel.trim().toUpperCase(Locale.ROOT) : CHANNEL_MOCK;
        if (!CHANNEL_MOCK.equals(safeChannel)) {
            throw new BizException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "当前仅支持 Mock 渠道对账");
        }

        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = start.plusDays(1);
        List<PaymentOrder> payments = paymentOrderMapper.selectList(new LambdaQueryWrapper<PaymentOrder>()
                .eq(PaymentOrder::getStatus, STATUS_SUCCESS)
                .ge(PaymentOrder::getPaidAt, start)
                .lt(PaymentOrder::getPaidAt, end)
                .orderByAsc(PaymentOrder::getId));

        ReconciliationBatch batch = batchMapper.selectOne(new LambdaQueryWrapper<ReconciliationBatch>()
                .eq(ReconciliationBatch::getBillDate, date)
                .eq(ReconciliationBatch::getChannel, safeChannel));
        boolean created = batch == null;
        if (created) {
            batch = new ReconciliationBatch();
            batch.setBillDate(date);
            batch.setChannel(safeChannel);
            batch.setStatus("RUNNING");
            batchMapper.insert(batch);
        } else {
            diffMapper.delete(new LambdaQueryWrapper<ReconciliationDiff>()
                    .eq(ReconciliationDiff::getBatchId, batch.getId()));
        }

        List<ReconciliationDiff> diffs = new ArrayList<>();
        long totalAmount = 0L;
        for (PaymentOrder payment : payments) {
            totalAmount += payment.getAmountCent() == null ? 0 : payment.getAmountCent();
            OrderInfo order = orderInfoMapper.selectById(payment.getOrderId());
            if (order == null) {
                diffs.add(diff(batch.getId(), payment.getPaymentNo(), "LOCAL_ONLY",
                        payment.getAmountCent(), null, "本地支付单找不到对应订单"));
                continue;
            }
            if (!Objects.equals(payment.getAmountCent(), order.getPayAmountCent())) {
                diffs.add(diff(batch.getId(), payment.getPaymentNo(), "AMOUNT_MISMATCH",
                        payment.getAmountCent(), order.getPayAmountCent(), "支付单金额与订单实付金额不一致"));
                continue;
            }
            if (!CONSISTENT_ORDER_STATUSES.contains(order.getStatus())) {
                diffs.add(diff(batch.getId(), payment.getPaymentNo(), "STATUS_MISMATCH",
                        payment.getAmountCent(), payment.getAmountCent(),
                        "支付成功但订单状态为 " + order.getStatus()));
            }
        }
        diffs.forEach(diffMapper::insert);

        batch.setTotalCount(payments.size());
        batch.setTotalAmountCent(totalAmount);
        batch.setDiffCount(diffs.size());
        batch.setStatus("DONE");
        batch.setFinishedAt(LocalDateTime.now());
        batchMapper.updateById(batch);
        if (created) {
            // updateById 不回填 created_at，重新查询以返回完整字段
            batch = batchMapper.selectById(batch.getId());
        }
        log.info("对账完成：date={}, channel={}, total={}, amountCent={}, diff={}",
                date, safeChannel, payments.size(), totalAmount, diffs.size());
        return toVO(batch, diffs);
    }

    public ReconciliationBatchVO detail(Long batchId) {
        ReconciliationBatch batch = batchMapper.selectById(batchId);
        if (batch == null) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "对账批次不存在");
        }
        List<ReconciliationDiff> diffs = diffMapper.selectList(
                new LambdaQueryWrapper<ReconciliationDiff>()
                        .eq(ReconciliationDiff::getBatchId, batchId)
                        .orderByAsc(ReconciliationDiff::getId));
        return toVO(batch, diffs);
    }

    private ReconciliationDiff diff(Long batchId, String paymentNo, String type,
                                    Long localAmount, Long channelAmount, String remark) {
        ReconciliationDiff diff = new ReconciliationDiff();
        diff.setBatchId(batchId);
        diff.setPaymentNo(paymentNo);
        diff.setType(type);
        diff.setLocalAmountCent(localAmount);
        diff.setChannelAmountCent(channelAmount);
        diff.setRemark(remark);
        return diff;
    }

    private ReconciliationBatchVO toVO(ReconciliationBatch batch, List<ReconciliationDiff> diffs) {
        ReconciliationBatchVO vo = new ReconciliationBatchVO();
        vo.setId(batch.getId());
        vo.setBillDate(batch.getBillDate());
        vo.setChannel(batch.getChannel());
        vo.setTotalCount(batch.getTotalCount());
        vo.setTotalAmountCent(batch.getTotalAmountCent());
        vo.setDiffCount(batch.getDiffCount());
        vo.setStatus(batch.getStatus());
        vo.setFinishedAt(batch.getFinishedAt());
        vo.setCreatedAt(batch.getCreatedAt());
        vo.setDiffs(diffs.stream().map(this::toDiffVO).toList());
        return vo;
    }

    private ReconciliationDiffVO toDiffVO(ReconciliationDiff diff) {
        ReconciliationDiffVO vo = new ReconciliationDiffVO();
        vo.setPaymentNo(diff.getPaymentNo());
        vo.setType(diff.getType());
        vo.setLocalAmountCent(diff.getLocalAmountCent());
        vo.setChannelAmountCent(diff.getChannelAmountCent());
        vo.setRemark(diff.getRemark());
        vo.setCreatedAt(diff.getCreatedAt());
        return vo;
    }
}
