package com.travel.trade.reconcile.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ReconciliationDiffVO {

    private String paymentNo;
    private String type;
    private Long localAmountCent;
    private Long channelAmountCent;
    private String remark;
    private LocalDateTime createdAt;
}
