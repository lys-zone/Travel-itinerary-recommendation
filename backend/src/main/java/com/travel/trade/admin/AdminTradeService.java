package com.travel.trade.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.PageData;
import com.travel.trade.admin.dto.AdminOrderVO;
import com.travel.trade.admin.dto.AdminPaymentVO;
import com.travel.trade.admin.dto.AdminRefundVO;
import com.travel.trade.admin.dto.AdminTicketVO;
import com.travel.trade.fulfillment.entity.TicketCode;
import com.travel.trade.fulfillment.mapper.TicketCodeMapper;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.trade.payment.entity.PaymentOrder;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import com.travel.trade.refund.entity.RefundOrder;
import com.travel.trade.refund.mapper.RefundOrderMapper;
import com.travel.user.entity.User;
import com.travel.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端交易只读查询。
 * <p>
 * 分页沿用项目现有写法（count + LIMIT/OFFSET），关联的订单、明细与用户
 * 统一批量查询，避免逐行回查造成 N+1。
 */
@Service
@RequiredArgsConstructor
public class AdminTradeService {

    private static final int MAX_PAGE_SIZE = 100;

    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final TicketCodeMapper ticketCodeMapper;
    private final UserMapper userMapper;

    public PageData<AdminOrderVO> listOrders(int page, int size, String status, String keyword) {
        int safePage = safePage(page);
        int safeSize = safeSize(size);
        LambdaQueryWrapper<OrderInfo> query = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(status)) {
            query.eq(OrderInfo::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(keyword)) {
            query.like(OrderInfo::getOrderNo, keyword.trim());
        }
        long total = orderInfoMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        query.orderByDesc(OrderInfo::getId).last(limitClause(safePage, safeSize));
        List<OrderInfo> orders = orderInfoMapper.selectList(query);

        Map<Long, List<OrderItem>> itemMap = loadOrderItems(
                orders.stream().map(OrderInfo::getId).toList());
        Map<Long, String> userNames = loadUserNames(
                orders.stream().map(OrderInfo::getUserId).toList());

        List<AdminOrderVO> list = orders.stream().map(order -> {
            List<OrderItem> items = itemMap.getOrDefault(order.getId(), List.of());
            AdminOrderVO vo = new AdminOrderVO();
            vo.setOrderNo(order.getOrderNo());
            vo.setUserId(order.getUserId());
            vo.setUserName(nameOf(userNames, order.getUserId()));
            vo.setTotalAmountCent(order.getTotalAmountCent());
            vo.setPayAmountCent(order.getPayAmountCent());
            vo.setStatus(order.getStatus());
            vo.setItemTitle(items.isEmpty() ? null : items.get(0).getProductTitle());
            vo.setItemCount(items.stream()
                    .map(OrderItem::getQuantity)
                    .filter(Objects::nonNull)
                    .mapToInt(Integer::intValue)
                    .sum());
            vo.setCloseReason(order.getCloseReason());
            vo.setPayExpireAt(order.getPayExpireAt());
            vo.setPaidAt(order.getPaidAt());
            vo.setCreatedAt(order.getCreatedAt());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, list);
    }

    public PageData<AdminPaymentVO> listPayments(int page, int size, String status, String keyword) {
        int safePage = safePage(page);
        int safeSize = safeSize(size);
        LambdaQueryWrapper<PaymentOrder> query = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(status)) {
            query.eq(PaymentOrder::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(keyword)) {
            query.like(PaymentOrder::getPaymentNo, keyword.trim());
        }
        long total = paymentOrderMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        query.orderByDesc(PaymentOrder::getId).last(limitClause(safePage, safeSize));
        List<PaymentOrder> payments = paymentOrderMapper.selectList(query);

        Map<Long, OrderInfo> orderMap = loadOrders(
                payments.stream().map(PaymentOrder::getOrderId).toList());
        Map<Long, String> userNames = loadUserNames(
                payments.stream().map(PaymentOrder::getUserId).toList());

        List<AdminPaymentVO> list = payments.stream().map(payment -> {
            OrderInfo order = orderMap.get(payment.getOrderId());
            AdminPaymentVO vo = new AdminPaymentVO();
            vo.setPaymentNo(payment.getPaymentNo());
            vo.setOrderNo(order == null ? null : order.getOrderNo());
            vo.setUserId(payment.getUserId());
            vo.setUserName(nameOf(userNames, payment.getUserId()));
            vo.setChannel(payment.getChannel());
            vo.setAmountCent(payment.getAmountCent());
            vo.setStatus(payment.getStatus());
            vo.setThirdTradeNo(payment.getThirdTradeNo());
            vo.setPaidAt(payment.getPaidAt());
            vo.setCreatedAt(payment.getCreatedAt());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, list);
    }

    public PageData<AdminRefundVO> listRefunds(int page, int size, String status, String keyword) {
        int safePage = safePage(page);
        int safeSize = safeSize(size);
        LambdaQueryWrapper<RefundOrder> query = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(status)) {
            query.eq(RefundOrder::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(keyword)) {
            query.like(RefundOrder::getRefundNo, keyword.trim());
        }
        long total = refundOrderMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        query.orderByDesc(RefundOrder::getId).last(limitClause(safePage, safeSize));
        List<RefundOrder> refunds = refundOrderMapper.selectList(query);

        Map<Long, OrderInfo> orderMap = loadOrders(
                refunds.stream().map(RefundOrder::getOrderId).toList());
        Map<Long, String> userNames = loadUserNames(
                refunds.stream().map(RefundOrder::getUserId).toList());

        List<AdminRefundVO> list = refunds.stream().map(refund -> {
            OrderInfo order = orderMap.get(refund.getOrderId());
            AdminRefundVO vo = new AdminRefundVO();
            vo.setRefundNo(refund.getRefundNo());
            vo.setOrderNo(order == null ? null : order.getOrderNo());
            vo.setUserId(refund.getUserId());
            vo.setUserName(nameOf(userNames, refund.getUserId()));
            vo.setAmountCent(refund.getAmountCent());
            vo.setReason(refund.getReason());
            vo.setStatus(refund.getStatus());
            vo.setThirdRefundNo(refund.getThirdRefundNo());
            vo.setRefundedAt(refund.getRefundedAt());
            vo.setCreatedAt(refund.getCreatedAt());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, list);
    }

    public PageData<AdminTicketVO> listTickets(int page, int size, String status,
                                               String keyword, String code) {
        int safePage = safePage(page);
        int safeSize = safeSize(size);
        LambdaQueryWrapper<TicketCode> query = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(status)) {
            query.eq(TicketCode::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(code)) {
            query.eq(TicketCode::getCode, code.trim());
        } else if (StringUtils.hasText(keyword)) {
            query.like(TicketCode::getCode, keyword.trim());
        }
        long total = ticketCodeMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        query.orderByDesc(TicketCode::getId).last(limitClause(safePage, safeSize));
        List<TicketCode> tickets = ticketCodeMapper.selectList(query);

        Map<Long, OrderInfo> orderMap = loadOrders(
                tickets.stream().map(TicketCode::getOrderId).toList());
        Map<Long, OrderItem> itemMap = loadItemsById(
                tickets.stream().map(TicketCode::getOrderItemId).toList());
        Map<Long, String> userNames = loadUserNames(
                tickets.stream().map(TicketCode::getUserId).toList());

        List<AdminTicketVO> list = tickets.stream().map(ticket -> {
            OrderInfo order = orderMap.get(ticket.getOrderId());
            OrderItem item = itemMap.get(ticket.getOrderItemId());
            AdminTicketVO vo = new AdminTicketVO();
            vo.setCode(ticket.getCode());
            vo.setOrderNo(order == null ? null : order.getOrderNo());
            vo.setUserId(ticket.getUserId());
            vo.setUserName(nameOf(userNames, ticket.getUserId()));
            vo.setProductTitle(item == null ? null : item.getProductTitle());
            vo.setSkuName(item == null ? null : item.getSkuName());
            vo.setStatus(ticket.getStatus());
            vo.setExpireAt(ticket.getExpireAt());
            vo.setVerifiedAt(ticket.getVerifiedAt());
            vo.setVerifiedBy(ticket.getVerifiedBy());
            vo.setCreatedAt(ticket.getCreatedAt());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, list);
    }

    private Map<Long, List<OrderItem>> loadOrderItems(List<Long> orderIds) {
        List<Long> ids = distinct(orderIds);
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, ids))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
    }

    private Map<Long, OrderItem> loadItemsById(List<Long> itemIds) {
        List<Long> ids = distinct(itemIds);
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return orderItemMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(OrderItem::getId, Function.identity()));
    }

    private Map<Long, OrderInfo> loadOrders(List<Long> orderIds) {
        List<Long> ids = distinct(orderIds);
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return orderInfoMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(OrderInfo::getId, Function.identity()));
    }

    private Map<Long, String> loadUserNames(Collection<Long> userIds) {
        List<Long> ids = distinct(userIds);
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return userMapper.selectBatchIds(ids).stream()
                .filter(user -> StringUtils.hasText(user.getNickname())
                        || StringUtils.hasText(user.getUsername()))
                .collect(Collectors.toMap(User::getId, user -> StringUtils.hasText(user.getNickname())
                        ? user.getNickname() : user.getUsername()));
    }

    private static String nameOf(Map<Long, String> userNames, Long userId) {
        if (userId == null) {
            return null;
        }
        String name = userNames.get(userId);
        return name != null ? name : "用户" + userId;
    }

    private static List<Long> distinct(Collection<Long> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static int safePage(int page) {
        return Math.max(page, 1);
    }

    private static int safeSize(int size) {
        return Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
    }

    private static String limitClause(int page, int size) {
        return "LIMIT " + size + " OFFSET " + (long) (page - 1) * size;
    }
}
