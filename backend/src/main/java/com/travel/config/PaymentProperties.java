package com.travel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 支付链路配置。
 * <p>
 * 当前只支持 MOCK 渠道，不产生真实资金。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.payment")
public class PaymentProperties {

    /** 当前仅支持 MOCK */
    private String channel = "MOCK";

    /** Mock 渠道创建支付单后是否自动置为成功（仍走回调日志与幂等流程） */
    private boolean mockAutoSuccess = true;

    /** 订单支付超时时间（分钟） */
    private int orderTimeoutMinutes = 15;

    private RateLimit rateLimit = new RateLimit();

    @Data
    public static class RateLimit {
        /** 单用户每分钟下单次数 */
        private int orderPerMinute = 10;
        /** 单 IP 每分钟下单次数（Nginx 反代后所有用户共享出口 IP，阈值放宽） */
        private int orderIpPerMinute = 60;
        /** 单用户每分钟发起支付次数 */
        private int payPerMinute = 10;
        /** 单 IP 每分钟发起支付次数 */
        private int payIpPerMinute = 60;
        /** 单 IP 每分钟回调次数 */
        private int callbackIpPerMinute = 120;
    }
}
