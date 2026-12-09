package com.travel.trade.reconcile.job;

import com.travel.trade.reconcile.service.ReconciliationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 每日对账：默认凌晨 2:30 对前一日 Mock 渠道支付单对账。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReconciliationScheduler {

    private final ReconciliationService reconciliationService;

    @Scheduled(cron = "${travel.payment.reconcile-cron:0 30 2 * * *}")
    public void runDaily() {
        try {
            reconciliationService.run(LocalDate.now().minusDays(1), "MOCK");
        } catch (Exception e) {
            log.warn("每日对账执行失败：{}", e.getMessage());
        }
    }
}
