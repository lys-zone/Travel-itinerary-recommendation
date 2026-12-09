package com.travel.trade.telemetry;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.behavior.dto.BehaviorEventRequest;
import com.travel.mq.BehaviorEventPublisher;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 交易埋点：复用行为事件 MQ 与 interaction 表，type 为 order_create / pay_success / refund。
 * 从订单明细解析景点，按 POI 逐条写入，供推荐算法按购买行为加权。
 */
@Component
@RequiredArgsConstructor
public class TradeTelemetry {

    private static final String TYPE_ORDER_CREATE = "order_create";
    private static final String TYPE_PAY_SUCCESS = "pay_success";
    private static final String TYPE_REFUND = "refund";

    private final BehaviorEventPublisher behaviorEventPublisher;
    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;

    public void orderCreated(Long userId, String orderNo, Long amountCent) {
        publish(TYPE_ORDER_CREATE, userId, orderNo, amountCent, null);
    }

    public void paySuccess(Long userId, String orderNo, Long amountCent) {
        publish(TYPE_PAY_SUCCESS, userId, orderNo, amountCent, null);
    }

    public void refund(Long userId, String orderNo, Long amountCent, String refundNo) {
        publish(TYPE_REFUND, userId, orderNo, amountCent, refundNo);
    }

    private void publish(String type, Long userId, String orderNo, Long amountCent, String refundNo) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("orderNo", orderNo);
        context.put("amountCent", amountCent);
        if (refundNo != null) {
            context.put("refundNo", refundNo);
        }
        List<Long> poiIds = resolvePoiIds(orderNo);
        if (poiIds.isEmpty()) {
            // 虚拟权益等没有景点归属的订单，保留一条无 POI 的事件用于交易分析
            publishOne(type, userId, null, context);
            return;
        }
        for (Long poiId : poiIds) {
            publishOne(type, userId, poiId, context);
        }
    }

    private void publishOne(String type, Long userId, Long poiId, Map<String, Object> context) {
        BehaviorEventRequest request = new BehaviorEventRequest();
        request.setType(type);
        request.setPoiId(poiId);
        request.setScore(scoreOf(type));
        request.setContext(context);
        behaviorEventPublisher.publish(request, userId);
    }

    /** 购买权重高于浏览，退款作为负反馈 */
    private static BigDecimal scoreOf(String type) {
        return switch (type) {
            case TYPE_PAY_SUCCESS -> BigDecimal.valueOf(2.0);
            case TYPE_REFUND -> BigDecimal.valueOf(-1.0);
            default -> BigDecimal.ONE;
        };
    }

    private List<Long> resolvePoiIds(String orderNo) {
        OrderInfo order = orderInfoMapper.selectOne(new LambdaQueryWrapper<OrderInfo>()
                .eq(OrderInfo::getOrderNo, orderNo)
                .select(OrderInfo::getId)
                .last("LIMIT 1"));
        if (order == null) {
            return List.of();
        }
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())
                        .isNotNull(OrderItem::getPoiId)
                        .select(OrderItem::getPoiId))
                .stream()
                .map(OrderItem::getPoiId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }
}
