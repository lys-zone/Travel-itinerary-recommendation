package com.travel.trade.fulfillment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.mq.PaymentSuccessMessage;
import com.travel.trade.fulfillment.dto.EntitlementVO;
import com.travel.trade.fulfillment.dto.TicketCodeVO;
import com.travel.trade.fulfillment.entity.TicketCode;
import com.travel.trade.fulfillment.entity.UserEntitlement;
import com.travel.trade.fulfillment.mapper.TicketCodeMapper;
import com.travel.trade.fulfillment.mapper.UserEntitlementMapper;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.entity.OrderStatusLog;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.trade.order.mapper.OrderStatusLogMapper;
import com.travel.trade.product.entity.Product;
import com.travel.trade.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 履约：支付成功后开通权益或生成核销码，并把订单推进到已完成。
 * <p>
 * 订单状态使用条件更新（PAID → FULFILLING → COMPLETED），权益与核销码使用
 * 唯一键 + 幂等写入，因此重复消费 payment.success 不会重复发放。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FulfillmentService {

    private static final String STATUS_PAID = "PAID";
    private static final String STATUS_FULFILLING = "FULFILLING";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String TYPE_UNLOCK = "UNLOCK";
    private static final String TICKET_UNUSED = "UNUSED";

    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final ProductMapper productMapper;
    private final UserEntitlementMapper entitlementMapper;
    private final TicketCodeMapper ticketCodeMapper;

    /**
     * 处理支付成功事件。已完成后直接返回，保证重复消息幂等。
     */
    @Transactional
    public void fulfill(PaymentSuccessMessage message) {
        OrderInfo order = orderInfoMapper.selectById(message.orderId());
        if (order == null) {
            log.warn("履约跳过：订单不存在，orderId={}", message.orderId());
            return;
        }
        if (STATUS_COMPLETED.equals(order.getStatus())) {
            return;
        }
        if (!STATUS_PAID.equals(order.getStatus()) && !STATUS_FULFILLING.equals(order.getStatus())) {
            log.warn("履约跳过：订单状态不可履约，orderNo={}, status={}",
                    order.getOrderNo(), order.getStatus());
            return;
        }

        if (STATUS_PAID.equals(order.getStatus())
                && orderInfoMapper.markFulfilling(order.getId()) == 1) {
            writeStatusLog(order.getId(), STATUS_PAID, STATUS_FULFILLING,
                    "SYSTEM", null, "支付成功，开始履约");
        }

        LocalDateTime now = LocalDateTime.now();
        int entitlements = 0;
        int tickets = 0;
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId())
                .orderByAsc(OrderItem::getId));
        for (OrderItem item : items) {
            Product product = productMapper.selectById(item.getProductId());
            if (product == null) {
                log.warn("履约跳过明细：商品不存在，orderNo={}, productId={}",
                        order.getOrderNo(), item.getProductId());
                continue;
            }
            if (TYPE_UNLOCK.equals(product.getType())) {
                // 商品可配置固定权益编码（如 ITINERARY_GUIDE），未配置时按商品维度回落
                String code = StringUtils.hasText(product.getEntitlementCode())
                        ? product.getEntitlementCode()
                        : "UNLOCK_" + product.getId();
                entitlementMapper.upsert(order.getUserId(), code, order.getId(), null);
                entitlements++;
            } else {
                int quantity = item.getQuantity() == null ? 0 : item.getQuantity();
                for (int index = 1; index <= quantity; index++) {
                    String code = buildTicketCode(order.getId(), item.getId(), index);
                    tickets += ticketCodeMapper.insertIgnore(order.getId(), item.getId(),
                            order.getUserId(), code, null);
                }
            }
        }

        if (orderInfoMapper.markCompleted(order.getId(), now) == 1) {
            writeStatusLog(order.getId(),
                    STATUS_FULFILLING, STATUS_COMPLETED, "SYSTEM", null,
                    "履约完成：权益 " + entitlements + " 项，核销码 " + tickets + " 个");
            log.info("履约完成：orderNo={}, entitlements={}, tickets={}",
                    order.getOrderNo(), entitlements, tickets);
        }
    }

    /** 退款成功后回收权益并作废未使用的核销码，已核销的核销码保持 USED */
    @Transactional
    public void revokeByOrder(Long orderId) {
        LocalDateTime now = LocalDateTime.now();
        entitlementMapper.revokeByOrderId(orderId, now);
        ticketCodeMapper.refundByOrderId(orderId);
    }

    /** 我的权益（仅有效记录） */
    public List<EntitlementVO> listEntitlements(Long userId) {
        return entitlementMapper.selectList(new LambdaQueryWrapper<UserEntitlement>()
                        .eq(UserEntitlement::getUserId, userId)
                        .eq(UserEntitlement::getStatus, 1)
                        .orderByDesc(UserEntitlement::getId))
                .stream().map(this::toEntitlementVO).toList();
    }

    /** 我的核销码，可按状态过滤（UNUSED/USED/REFUNDED） */
    public List<TicketCodeVO> listTickets(Long userId, String status) {
        LambdaQueryWrapper<TicketCode> query = new LambdaQueryWrapper<TicketCode>()
                .eq(TicketCode::getUserId, userId);
        if (StringUtils.hasText(status)) {
            query.eq(TicketCode::getStatus, status.trim().toUpperCase());
        }
        List<TicketCode> tickets = ticketCodeMapper.selectList(query.orderByDesc(TicketCode::getId));
        if (tickets.isEmpty()) {
            return List.of();
        }

        Map<Long, OrderInfo> orderMap = orderInfoMapper.selectBatchIds(
                        tickets.stream().map(TicketCode::getOrderId).distinct().toList())
                .stream().collect(Collectors.toMap(OrderInfo::getId, Function.identity()));
        Map<Long, OrderItem> itemMap = orderItemMapper.selectBatchIds(
                        tickets.stream().map(TicketCode::getOrderItemId).distinct().toList())
                .stream().collect(Collectors.toMap(OrderItem::getId, Function.identity()));

        return tickets.stream().map(ticket -> toTicketVO(ticket,
                orderMap.get(ticket.getOrderId()), itemMap.get(ticket.getOrderItemId()))).toList();
    }

    /**
     * 管理端核销：仅 UNUSED 可以核销，重复核销返回 409（16116）。
     */
    @Transactional
    public TicketCodeVO verify(String code, Long operatorId) {
        TicketCode ticket = ticketCodeMapper.selectOne(new LambdaQueryWrapper<TicketCode>()
                .eq(TicketCode::getCode, code));
        if (ticket == null) {
            throw new BizException(ErrorCode.TICKET_NOT_FOUND);
        }
        if (ticketCodeMapper.verify(code, operatorId, LocalDateTime.now()) == 0) {
            throw new BizException(ErrorCode.TICKET_ALREADY_USED);
        }
        ticket.setStatus("USED");
        ticket.setVerifiedAt(LocalDateTime.now());
        ticket.setVerifiedBy(operatorId);

        OrderInfo order = orderInfoMapper.selectById(ticket.getOrderId());
        OrderItem item = orderItemMapper.selectById(ticket.getOrderItemId());
        return toTicketVO(ticket, order, item);
    }

    /** 码值由订单 + 明细 + 序号确定，天然去重 */
    private static String buildTicketCode(Long orderId, Long orderItemId, int index) {
        return "T" + orderId + "I" + orderItemId + "N" + index;
    }

    private EntitlementVO toEntitlementVO(UserEntitlement entitlement) {
        EntitlementVO vo = new EntitlementVO();
        vo.setEntitlementCode(entitlement.getEntitlementCode());
        vo.setSourceOrderId(entitlement.getSourceOrderId());
        vo.setStatus(entitlement.getStatus());
        vo.setExpireAt(entitlement.getExpireAt());
        vo.setCreatedAt(entitlement.getCreatedAt());
        return vo;
    }

    private TicketCodeVO toTicketVO(TicketCode ticket, OrderInfo order, OrderItem item) {
        TicketCodeVO vo = new TicketCodeVO();
        vo.setCode(ticket.getCode());
        vo.setStatus(ticket.getStatus());
        vo.setOrderNo(order == null ? null : order.getOrderNo());
        vo.setProductTitle(item == null ? null : item.getProductTitle());
        vo.setSkuName(item == null ? null : item.getSkuName());
        vo.setExpireAt(ticket.getExpireAt());
        vo.setVerifiedAt(ticket.getVerifiedAt());
        vo.setCreatedAt(ticket.getCreatedAt());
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
}
