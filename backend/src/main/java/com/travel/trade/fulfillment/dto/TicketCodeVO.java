package com.travel.trade.fulfillment.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 核销码。附带订单号与商品快照，便于前端直接展示。
 */
@Data
public class TicketCodeVO {

    private String code;
    private String status;
    private String orderNo;
    private String productTitle;
    private String skuName;
    private LocalDateTime expireAt;
    private LocalDateTime verifiedAt;
    private LocalDateTime createdAt;
}
