package com.travel.trade.product.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ProductSummaryVO {

    private Long id;
    private String type;
    private String title;
    private String subtitle;
    private String coverUrl;
    /** 关联景点 ID（多个 SKU 时取首个非空值）；纯权益商品为空 */
    private Long poiId;
    /** 在售 SKU 最低价，单位分；无在售 SKU 时为空 */
    private Long minPriceCent;
    private Integer skuCount;
    private LocalDateTime saleStart;
    private LocalDateTime saleEnd;
}
