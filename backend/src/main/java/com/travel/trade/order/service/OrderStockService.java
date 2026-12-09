package com.travel.trade.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.trade.product.entity.Product;
import com.travel.trade.product.mapper.ProductMapper;
import com.travel.trade.product.mapper.ProductSkuMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 订单库存释放：取消、超时关单、退款成功共用同一套规则。
 */
@Service
@RequiredArgsConstructor
public class OrderStockService {

    private static final String PRODUCT_TYPE_UNLOCK = "UNLOCK";

    private final OrderItemMapper orderItemMapper;
    private final ProductMapper productMapper;
    private final ProductSkuMapper productSkuMapper;

    /** 释放订单占用的库存；虚拟权益下单时未扣库存，回补时跳过 */
    public void release(Long orderId) {
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        for (OrderItem item : items) {
            Product product = productMapper.selectById(item.getProductId());
            if (product != null && PRODUCT_TYPE_UNLOCK.equals(product.getType())) {
                continue;
            }
            productSkuMapper.increaseStock(item.getSkuId(), item.getQuantity());
        }
    }
}
