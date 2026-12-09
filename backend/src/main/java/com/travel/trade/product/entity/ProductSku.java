package com.travel.trade.product.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商品 SKU。价格统一使用分（bigint），避免浮点误差。
 */
@Data
@TableName("product_sku")
public class ProductSku {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long productId;
    private String name;
    /** 单价，单位分 */
    private Long priceCent;
    private Integer stock;
    private Integer limitPerUser;
    private Long poiId;
    /** 有效天数，门票/套餐使用 */
    private Integer validDays;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
