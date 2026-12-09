package com.travel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ 拓扑与开关配置。
 * <p>
 * 队列名集中在这里，避免散落在 @RabbitListener 或业务代码中。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.mq")
public class MqProperties {

    /** 关闭后跳过 MQ 投递，业务回落本地异步或直接落库 */
    private boolean enabled = true;

    /**
     * 单次投递的等待上限（毫秒）。Broker 不可达时连接重试可能远超 1 秒，
     * 超时后直接返回 false 让业务回落，避免拖慢上报/推荐接口。
     */
    private long publishTimeoutMs = 1000;

    private String exchange = "travel.topic";

    private String dlx = "travel.dlx";

    private String dlq = "travel.dlq";

    private Queues queues = new Queues();

    @Data
    public static class Queues {
        private String behavior = "behavior.event.queue";
        private String recLog = "rec.log.queue";
        private String poiSync = "poi.sync.queue";
        private String postSync = "post.sync.queue";
        private String notifyComment = "notify.comment.queue";
        private String counterFlush = "counter.flush.queue";
        /** 支付成功事件：履约、通知、埋点 */
        private String paymentSuccess = "payment.success.queue";
        /** 订单超时延迟队列，过期后死信到 order.close.queue */
        private String orderDelay = "order.delay.queue";
        /** 关单消费者 */
        private String orderClose = "order.close.queue";
        /** 退款成功事件 */
        private String refundSuccess = "refund.success.queue";
        /** 支付/退款站内通知 */
        private String notifyPayment = "notify.payment.queue";
        /** 日对账任务 */
        private String reconciliation = "reconciliation.queue";
    }
}
