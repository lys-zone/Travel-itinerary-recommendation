package com.travel.trade.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端订单列表项。只读展示，金额单位为分。
 */
@Data
public class AdminOrderVO {

    private String orderNo;
    private Long userId;
    private String userName;
    private Long totalAmountCent;
    private Long payAmountCent;
    private String status;
    private String itemTitle;
    private Integer itemCount;
    private String closeReason;
    private LocalDateTime payExpireAt;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
