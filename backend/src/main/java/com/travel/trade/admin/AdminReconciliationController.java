package com.travel.trade.admin;

import com.travel.common.Result;
import com.travel.trade.reconcile.dto.ReconciliationBatchVO;
import com.travel.trade.reconcile.service.ReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 管理端对账。鉴权由 SecurityConfig 统一拦截：/api/admin/** 需要 ROLE_ADMIN。
 */
@Tag(name = "管理端-对账")
@RestController
@RequestMapping("/api/admin/reconciliation")
@RequiredArgsConstructor
public class AdminReconciliationController {

    private final ReconciliationService reconciliationService;

    @Operation(summary = "触发对账（默认当天、Mock 渠道，重复执行覆盖同一批次）")
    @PostMapping("/run")
    public Result<ReconciliationBatchVO> run(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate billDate,
            @RequestParam(defaultValue = "MOCK") String channel) {
        return Result.ok(reconciliationService.run(billDate, channel));
    }

    @Operation(summary = "对账批次与差异")
    @GetMapping("/{batchId}")
    public Result<ReconciliationBatchVO> detail(@PathVariable Long batchId) {
        return Result.ok(reconciliationService.detail(batchId));
    }
}
