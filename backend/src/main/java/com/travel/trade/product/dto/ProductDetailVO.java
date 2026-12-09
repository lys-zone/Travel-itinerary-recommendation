package com.travel.trade.product.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class ProductDetailVO {

    private Long id;
    private String type;
    private String title;
    private String subtitle;
    private String coverUrl;
    private String description;
    private LocalDateTime saleStart;
    private LocalDateTime saleEnd;
    private List<ProductSkuVO> skus;
}
