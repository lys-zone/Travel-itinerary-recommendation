package com.travel.trade.payment.gateway;

import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.payment.entity.PaymentOrder;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模拟渠道：不产生真实资金，收银台展示模拟支付按钮。
 */
@Component
public class MockGateway implements PaymentGateway {

    public static final String CHANNEL = "MOCK";

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean ready() {
        return true;
    }

    @Override
    public Map<String, Object> prepay(PaymentOrder payment, OrderInfo order) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("channel", CHANNEL);
        params.put("paymentNo", payment.getPaymentNo());
        params.put("amountCent", payment.getAmountCent());
        params.put("mockSuccessUrl", "/api/payments/mock/" + payment.getPaymentNo() + "/success");
        return params;
    }
}
