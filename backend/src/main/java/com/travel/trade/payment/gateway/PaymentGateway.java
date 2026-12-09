package com.travel.trade.payment.gateway;

import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.payment.entity.PaymentOrder;

import java.util.Map;

/**
 * 支付渠道网关。当前只实现 Mock 渠道，不产生真实资金。
 */
public interface PaymentGateway {

    String channel();

    /** 渠道配置是否完整可用 */
    boolean ready();

    /** 返回收银台参数 */
    Map<String, Object> prepay(PaymentOrder payment, OrderInfo order);
}
