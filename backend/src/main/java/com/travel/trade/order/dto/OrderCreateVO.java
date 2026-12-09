package com.travel.trade.order.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
public class OrderCreateVO {

    private String orderNo;
    private String status;
    /** 应付金额，单位分 */
    private Long payAmountCent;
    private LocalDateTime payExpireAt;
}
