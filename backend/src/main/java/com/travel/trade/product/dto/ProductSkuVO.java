package com.travel.trade.product.dto;

import lombok.Data;

@Data
public class ProductSkuVO {

    private Long id;
    private String name;
    /** 单价，单位分 */
    private Long priceCent;
    private Integer stock;
    private Integer limitPerUser;
    private Long poiId;
    private Integer validDays;
    private Integer status;
}
