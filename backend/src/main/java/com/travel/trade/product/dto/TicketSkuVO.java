package com.travel.trade.product.dto;

import lombok.Data;

/**
 * 行程页可下单的门票规格：带上商品信息，前端可直接跳确认订单页。
 */
@Data
public class TicketSkuVO {

    private Long productId;
    private String productTitle;
    private Long skuId;
    private String name;
    /** 单价，单位分 */
    private Long priceCent;
    private Integer stock;
    private Integer limitPerUser;
}
