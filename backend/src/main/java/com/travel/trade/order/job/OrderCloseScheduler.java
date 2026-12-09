package com.travel.trade.order.job;

import com.travel.trade.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 超时关单兜底扫描。
 * <p>
 * 消息队列不可用、消息丢失或 TTL 配置不一致时，每分钟扫描已过期订单补关；
 * 与消费者并发时依赖订单状态条件更新，不会重复释放库存。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderCloseScheduler {

    private final OrderService orderService;

    @Scheduled(initialDelayString = "${travel.payment.close-scan-interval-ms:60000}",
            fixedDelayString = "${travel.payment.close-scan-interval-ms:60000}")
    public void scanExpiredOrders() {
        List<String> orderNos = orderService.findExpiredOrderNos(100);
        if (orderNos.isEmpty()) {
            return;
        }
        int closed = 0;
        for (String orderNo : orderNos) {
            try {
                if (orderService.closeTimeoutOrder(orderNo)) {
                    closed++;
                }
            } catch (Exception e) {
                log.warn("超时关单失败：orderNo={}, error={}", orderNo, e.getMessage());
            }
        }
        log.info("订单超时扫描：候选 {} 笔，关闭 {} 笔", orderNos.size(), closed);
    }
}
