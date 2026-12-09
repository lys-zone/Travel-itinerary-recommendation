package com.travel.trade.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端核销码列表项。
 */
@Data
public class AdminTicketVO {

    private String code;
    private String orderNo;
    private Long userId;
    private String userName;
    private String productTitle;
    private String skuName;
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime verifiedAt;
    private Long verifiedBy;
    private LocalDateTime createdAt;
}
