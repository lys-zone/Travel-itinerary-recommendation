package com.travel.trade.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.config.PaymentProperties;
import com.travel.mq.OrderEventPublisher;
import com.travel.trade.order.dto.OrderBatchCreateRequest;
import com.travel.trade.order.dto.OrderCreateRequest;
import com.travel.trade.order.dto.OrderCreateVO;
import com.travel.trade.order.dto.OrderDetailVO;
import com.travel.trade.order.dto.OrderItemVO;
import com.travel.trade.order.dto.OrderStatusLogVO;
import com.travel.trade.order.dto.OrderSummaryVO;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.entity.OrderStatusLog;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.trade.order.mapper.OrderStatusLogMapper;
import com.travel.trade.payment.mapper.PaymentOrderMapper;
import com.travel.trade.product.entity.Product;
import com.travel.trade.product.entity.ProductSku;
import com.travel.trade.product.mapper.ProductMapper;
import com.travel.trade.product.mapper.ProductSkuMapper;
import com.travel.trade.product.service.ProductService;
import com.travel.trade.telemetry.TradeTelemetry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * 订单创建、查询与取消。
 * <p>
 * 防重三层：先按 (user_id, client_token) 查询、Redis SETNX 创建锁、数据库唯一键兜底。
 * 金额只按服务端 SKU 重新计算，库存使用 stock >= quantity 条件更新，与订单写入同事务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private static final String STATUS_PENDING_PAY = "PENDING_PAY";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_CLOSED = "CLOSED";
    private static final String PRODUCT_TYPE_UNLOCK = "UNLOCK";
    private static final String CLOSE_REASON_USER = "USER_CANCEL";
    private static final String CLOSE_REASON_TIMEOUT = "PAY_TIMEOUT";
    private static final String CREATE_LOCK_PREFIX = "order:create:";
    private static final Duration CREATE_LOCK_TTL = Duration.ofMinutes(10);
    private static final int MAX_PAGE_SIZE = 50;
    private static final DateTimeFormatter ORDER_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final OrderStockService orderStockService;
    private final ProductMapper productMapper;
    private final ProductSkuMapper productSkuMapper;
    private final ProductService productService;
    private final PaymentOrderMapper paymentOrderMapper;
    private final StringRedisTemplate redisTemplate;
    private final OrderEventPublisher orderEventPublisher;
    private final PaymentProperties paymentProperties;
    private final TradeTelemetry tradeTelemetry;

    @Transactional
    public OrderCreateVO create(OrderCreateRequest request, Long userId) {
        String clientToken = request.getClientToken().trim();
        OrderInfo existing = findByClientToken(userId, clientToken);
        if (existing != null) {
            return toCreateVO(existing);
        }

        String lockKey = CREATE_LOCK_PREFIX + userId + ":" + clientToken;
        if (!acquireCreateLock(lockKey)) {
            OrderInfo concurrent = findByClientToken(userId, clientToken);
            if (concurrent != null) {
                return toCreateVO(concurrent);
            }
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "订单正在创建，请勿重复提交");
        }

        boolean created = false;
        try {
            OrderCreateVO result = doCreate(request, userId, clientToken);
            created = true;
            return result;
        } finally {
            if (!created) {
                releaseCreateLock(lockKey);
            }
        }
    }

    /**
     * 多明细下单：复用单 SKU 的防重与计价规则，整单一个事务。
     * 按 skuId 升序扣减库存，避免并发下交叉加锁死锁；任一明细失败整单回滚。
     */
    @Transactional
    public OrderCreateVO createBatch(OrderBatchCreateRequest request, Long userId) {
        String clientToken = request.getClientToken().trim();
        OrderInfo existing = findByClientToken(userId, clientToken);
        if (existing != null) {
            return toCreateVO(existing);
        }

        String lockKey = CREATE_LOCK_PREFIX + userId + ":" + clientToken;
        if (!acquireCreateLock(lockKey)) {
            OrderInfo concurrent = findByClientToken(userId, clientToken);
            if (concurrent != null) {
                return toCreateVO(concurrent);
            }
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "订单正在创建，请勿重复提交");
        }

        boolean created = false;
        try {
            OrderCreateVO result = doCreateBatch(request, userId, clientToken);
            created = true;
            return result;
        } finally {
            if (!created) {
                releaseCreateLock(lockKey);
            }
        }
    }

    public PageData<OrderSummaryVO> list(int page, int size, String status, Long userId) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<OrderInfo> query = new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getUserId, userId);
        if (StringUtils.hasText(status)) {
            query.eq(OrderInfo::getStatus, status.trim());
        }
        long total = orderInfoMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }

        query.orderByDesc(OrderInfo::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize);
        List<OrderInfo> orders = orderInfoMapper.selectList(query);
        Map<Long, List<OrderItem>> itemMap = loadItems(orders.stream().map(OrderInfo::getId).toList());

        List<OrderSummaryVO> items = orders.stream().map(order -> {
            List<OrderItem> orderItems = itemMap.getOrDefault(order.getId(), List.of());
            OrderSummaryVO vo = new OrderSummaryVO();
            vo.setOrderNo(order.getOrderNo());
            vo.setStatus(order.getStatus());
            vo.setPayAmountCent(order.getPayAmountCent());
            vo.setPayExpireAt(order.getPayExpireAt());
            vo.setCreatedAt(order.getCreatedAt());
            vo.setItemCount(orderItems.stream()
                    .map(OrderItem::getQuantity)
                    .filter(q -> q != null)
                    .mapToInt(Integer::intValue)
                    .sum());
            vo.setItemTitle(orderItems.isEmpty() ? null : orderItems.get(0).getProductTitle());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, items);
    }

    public OrderDetailVO detail(String orderNo, Long userId) {
        OrderInfo order = requireOwnedOrder(orderNo, userId);
        OrderDetailVO vo = new OrderDetailVO();
        vo.setId(order.getId());
        vo.setOrderNo(order.getOrderNo());
        vo.setStatus(order.getStatus());
        vo.setTotalAmountCent(order.getTotalAmountCent());
        vo.setDiscountAmountCent(order.getDiscountAmountCent());
        vo.setPayAmountCent(order.getPayAmountCent());
        vo.setPayExpireAt(order.getPayExpireAt());
        vo.setPaidAt(order.getPaidAt());
        vo.setCompletedAt(order.getCompletedAt());
        vo.setCancelledAt(order.getCancelledAt());
        vo.setCloseReason(order.getCloseReason());
        vo.setCreatedAt(order.getCreatedAt());
        vo.setItems(orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())
                        .orderByAsc(OrderItem::getId))
                .stream().map(this::toItemVO).toList());
        vo.setLogs(orderStatusLogMapper.selectList(new LambdaQueryWrapper<OrderStatusLog>()
                        .eq(OrderStatusLog::getOrderId, order.getId())
                        .orderByAsc(OrderStatusLog::getId))
                .stream().map(this::toLogVO).toList());
        return vo;
    }

    @Transactional
    public void cancel(String orderNo, Long userId) {
        OrderInfo order = requireOwnedOrder(orderNo, userId);
        if (!STATUS_PENDING_PAY.equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "只有待支付订单可以取消");
        }
        int rows = orderInfoMapper.closePending(order.getId(), STATUS_CANCELLED,
                LocalDateTime.now(), CLOSE_REASON_USER);
        if (rows == 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "订单状态已变化，请刷新后重试");
        }
        orderStockService.release(order.getId());
        writeStatusLog(order.getId(), STATUS_PENDING_PAY, STATUS_CANCELLED,
                "USER", userId, "用户取消订单");
    }

    /**
     * 超时关单：只处理仍为 PENDING_PAY 且已到支付截止时间的订单。
     * <p>
     * 延迟消息重复投递、消息消费者与定时扫描并发时，
     * 依靠 status 条件更新保证库存只释放一次、日志只写一次。
     */
    @Transactional
    public boolean closeTimeoutOrder(String orderNo) {
        OrderInfo order = orderInfoMapper.selectOne(new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getOrderNo, orderNo));
        if (order == null || !STATUS_PENDING_PAY.equals(order.getStatus())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (order.getPayExpireAt() != null
                && order.getPayExpireAt().isAfter(now.plusSeconds(2))) {
            // 消息早到（例如队列 TTL 与订单超时配置不一致），最多容忍 2 秒的秒级舍入误差
            return false;
        }
        int rows = orderInfoMapper.closePending(order.getId(), STATUS_CLOSED, now, CLOSE_REASON_TIMEOUT);
        if (rows == 0) {
            return false;
        }
        orderStockService.release(order.getId());
        paymentOrderMapper.closeActiveByOrderId(order.getId(), now);
        writeStatusLog(order.getId(), STATUS_PENDING_PAY, STATUS_CLOSED,
                "SYSTEM", null, "支付超时自动关闭");
        return true;
    }

    /** 定时扫描兜底：返回已过期但仍待支付的订单号 */
    public List<String> findExpiredOrderNos(int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 500);
        return orderInfoMapper.selectList(new LambdaQueryWrapper<OrderInfo>()
                        .select(OrderInfo::getOrderNo)
                        .eq(OrderInfo::getStatus, STATUS_PENDING_PAY)
                        .le(OrderInfo::getPayExpireAt, LocalDateTime.now())
                        .orderByAsc(OrderInfo::getPayExpireAt)
                        .last("LIMIT " + safeLimit))
                .stream().map(OrderInfo::getOrderNo).toList();
    }

    private OrderCreateVO doCreate(OrderCreateRequest request, Long userId, String clientToken) {
        ProductService.PurchasableSku purchasable = productService.requirePurchasable(request.getSkuId());
        Product product = purchasable.product();
        ProductSku sku = purchasable.sku();

        int quantity = request.getQuantity();
        int limit = sku.getLimitPerUser() == null ? 1 : sku.getLimitPerUser();
        if (quantity > limit) {
            throw new BizException(ErrorCode.INVALID_PARAM, "购买数量超过每人限购数量");
        }

        boolean virtual = PRODUCT_TYPE_UNLOCK.equals(product.getType());
        if (!virtual && productSkuMapper.decreaseStock(sku.getId(), quantity) == 0) {
            throw new BizException(ErrorCode.OUT_OF_STOCK);
        }

        long unitPriceCent = sku.getPriceCent();
        long totalCent = unitPriceCent * quantity;
        LocalDateTime now = LocalDateTime.now();

        OrderInfo order = new OrderInfo();
        order.setOrderNo(generateOrderNo());
        order.setUserId(userId);
        order.setTotalAmountCent(totalCent);
        order.setDiscountAmountCent(0L);
        order.setPayAmountCent(totalCent);
        order.setStatus(STATUS_PENDING_PAY);
        order.setClientToken(clientToken);
        // 数据库 datetime 为秒级精度，先抹掉纳秒避免四舍五入导致超时消息略早于支付截止时间
        order.setPayExpireAt(now.plusMinutes(Math.max(paymentProperties.getOrderTimeoutMinutes(), 1))
                .withNano(0));
        orderInfoMapper.insert(order);

        OrderItem item = new OrderItem();
        item.setOrderId(order.getId());
        item.setProductId(product.getId());
        item.setSkuId(sku.getId());
        item.setProductTitle(product.getTitle());
        item.setSkuName(sku.getName());
        item.setPoiId(sku.getPoiId());
        item.setUnitPriceCent(unitPriceCent);
        item.setQuantity(quantity);
        item.setTotalCent(totalCent);
        orderItemMapper.insert(item);

        writeStatusLog(order.getId(), null, STATUS_PENDING_PAY, "USER", userId, "创建订单");
        publishTimeoutAfterCommit(order.getOrderNo());
        runAfterCommit(() -> tradeTelemetry.orderCreated(userId, order.getOrderNo(), order.getPayAmountCent()));
        return new OrderCreateVO(order.getOrderNo(), order.getStatus(),
                order.getPayAmountCent(), order.getPayExpireAt());
    }

    private OrderCreateVO doCreateBatch(OrderBatchCreateRequest request, Long userId,
                                        String clientToken) {
        // 同一 SKU 合并数量，并按 skuId 升序处理，固定加锁顺序避免并发死锁
        Map<Long, Integer> quantities = new TreeMap<>();
        for (OrderBatchCreateRequest.Item item : request.getItems()) {
            quantities.merge(item.getSkuId(), item.getQuantity(), Integer::sum);
        }

        List<OrderItem> items = new ArrayList<>();
        long totalCent = 0;
        for (Map.Entry<Long, Integer> entry : quantities.entrySet()) {
            ProductService.PurchasableSku purchasable = productService.requirePurchasable(entry.getKey());
            Product product = purchasable.product();
            ProductSku sku = purchasable.sku();
            int quantity = entry.getValue();
            int limit = sku.getLimitPerUser() == null ? 1 : sku.getLimitPerUser();
            if (quantity > limit) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "「" + sku.getName() + "」购买数量超过每人限购数量");
            }
            if (!PRODUCT_TYPE_UNLOCK.equals(product.getType())
                    && productSkuMapper.decreaseStock(sku.getId(), quantity) == 0) {
                throw new BizException(ErrorCode.OUT_OF_STOCK, "「" + sku.getName() + "」库存不足");
            }

            long itemTotal = sku.getPriceCent() * quantity;
            totalCent += itemTotal;

            OrderItem item = new OrderItem();
            item.setProductId(product.getId());
            item.setSkuId(sku.getId());
            item.setProductTitle(product.getTitle());
            item.setSkuName(sku.getName());
            item.setPoiId(sku.getPoiId());
            item.setUnitPriceCent(sku.getPriceCent());
            item.setQuantity(quantity);
            item.setTotalCent(itemTotal);
            items.add(item);
        }

        LocalDateTime now = LocalDateTime.now();
        OrderInfo order = new OrderInfo();
        order.setOrderNo(generateOrderNo());
        order.setUserId(userId);
        order.setTotalAmountCent(totalCent);
        order.setDiscountAmountCent(0L);
        order.setPayAmountCent(totalCent);
        order.setStatus(STATUS_PENDING_PAY);
        order.setClientToken(clientToken);
        order.setPayExpireAt(now.plusMinutes(Math.max(paymentProperties.getOrderTimeoutMinutes(), 1))
                .withNano(0));
        orderInfoMapper.insert(order);

        for (OrderItem item : items) {
            item.setOrderId(order.getId());
            orderItemMapper.insert(item);
        }

        writeStatusLog(order.getId(), null, STATUS_PENDING_PAY, "USER", userId,
                "创建订单（" + items.size() + " 个明细）");
        publishTimeoutAfterCommit(order.getOrderNo());
        runAfterCommit(() -> tradeTelemetry.orderCreated(userId, order.getOrderNo(),
                order.getPayAmountCent()));
        return new OrderCreateVO(order.getOrderNo(), order.getStatus(),
                order.getPayAmountCent(), order.getPayExpireAt());
    }

    /**
     * 事务提交后投递超时消息；投递失败不影响下单，
     * 由阶段 4 的定时扫描兜底关单。
     */
    private void publishTimeoutAfterCommit(String orderNo) {
        long delayMs = Math.max(paymentProperties.getOrderTimeoutMinutes(), 1) * 60_000L;
        runAfterCommit(() -> {
            if (!orderEventPublisher.publishTimeout(orderNo, delayMs)) {
                log.warn("订单超时消息投递失败，等待定时扫描兜底：orderNo={}", orderNo);
            }
        });
    }

    private OrderInfo requireOwnedOrder(String orderNo, Long userId) {
        OrderInfo order = orderInfoMapper.selectOne(new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getOrderNo, orderNo)
                .eq(OrderInfo::getUserId, userId));
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    private OrderInfo findByClientToken(Long userId, String clientToken) {
        return orderInfoMapper.selectOne(new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getUserId, userId)
                .eq(OrderInfo::getClientToken, clientToken));
    }

    /** Redis 异常时降级为无锁，数据库唯一键仍然兜底 */
    private boolean acquireCreateLock(String key) {
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForValue()
                    .setIfAbsent(key, "1", CREATE_LOCK_TTL));
        } catch (Exception e) {
            log.warn("下单防重锁不可用，降级为数据库唯一键兜底：{}", e.getMessage());
            return true;
        }
    }

    private void releaseCreateLock(String key) {
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            log.debug("释放下单防重锁失败，等待自动过期：{}", e.getMessage());
        }
    }

    private Map<Long, List<OrderItem>> loadItems(List<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, orderIds)
                        .orderByAsc(OrderItem::getId))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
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

    private static String generateOrderNo() {
        return "O" + ORDER_NO_TIME.format(LocalDateTime.now())
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }

    private static OrderCreateVO toCreateVO(OrderInfo order) {
        return new OrderCreateVO(order.getOrderNo(), order.getStatus(),
                order.getPayAmountCent(), order.getPayExpireAt());
    }

    private OrderItemVO toItemVO(OrderItem item) {
        OrderItemVO vo = new OrderItemVO();
        vo.setProductId(item.getProductId());
        vo.setSkuId(item.getSkuId());
        vo.setProductTitle(item.getProductTitle());
        vo.setSkuName(item.getSkuName());
        vo.setPoiId(item.getPoiId());
        vo.setUnitPriceCent(item.getUnitPriceCent());
        vo.setQuantity(item.getQuantity());
        vo.setTotalCent(item.getTotalCent());
        return vo;
    }

    private OrderStatusLogVO toLogVO(OrderStatusLog statusLog) {
        OrderStatusLogVO vo = new OrderStatusLogVO();
        vo.setFromStatus(statusLog.getFromStatus());
        vo.setToStatus(statusLog.getToStatus());
        vo.setOperatorType(statusLog.getOperatorType());
        vo.setRemark(statusLog.getRemark());
        vo.setCreatedAt(statusLog.getCreatedAt());
        return vo;
    }
}
