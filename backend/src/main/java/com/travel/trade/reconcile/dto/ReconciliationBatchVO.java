package com.travel.trade.reconcile.dto;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class ReconciliationBatchVO {

    private Long id;
    private LocalDate billDate;
    private String channel;
    private Integer totalCount;
    private Long totalAmountCent;
    private Integer diffCount;
    private String status;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
    private List<ReconciliationDiffVO> diffs;
}
