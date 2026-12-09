package com.travel.trade.fulfillment.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 我的权益。
 */
@Data
public class EntitlementVO {

    private String entitlementCode;
    private Long sourceOrderId;
    private Integer status;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
