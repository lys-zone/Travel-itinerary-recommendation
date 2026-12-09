package com.travel.trade.order.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class OrderStatusLogVO {

    private String fromStatus;
    private String toStatus;
    private String operatorType;
    private String remark;
    private LocalDateTime createdAt;
}
