package com.travel.trade.order.dto;

import lombok.Data;

@Data
public class OrderItemVO {

    private Long productId;
    private Long skuId;
    private String productTitle;
    private String skuName;
    private Long poiId;
    private Long unitPriceCent;
    private Integer quantity;
    private Long totalCent;
}
