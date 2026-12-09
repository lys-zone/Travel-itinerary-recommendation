package com.travel.trade.product.dto;

import lombok.Data;

import java.util.List;

/**
 * 按景点分组的在售门票，行程页直接展示。
 */
@Data
public class PoiTicketGroupVO {

    private Long poiId;
    private String poiName;
    private List<TicketSkuVO> skus;
}
