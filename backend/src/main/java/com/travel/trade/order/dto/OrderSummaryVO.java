package com.travel.trade.order.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class OrderSummaryVO {

    private String orderNo;
    private String status;
    private Long payAmountCent;
    private String itemTitle;
    private Integer itemCount;
    private LocalDateTime payExpireAt;
    private LocalDateTime createdAt;
}
