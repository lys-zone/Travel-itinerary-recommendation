package com.travel.trade.product.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 支付商品。
 * <p>
 * type 取值：UNLOCK（虚拟权益）/ TICKET（门票）/ PACKAGE（行程套餐）。
 * 金额不落在这里，统一由 SKU 的 price_cent 决定。
 */
@Data
@TableName("product")
public class Product {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String type;
    /** 权益编码：UNLOCK 商品发货时优先使用，为空回落 UNLOCK_{productId} */
    private String entitlementCode;
    private String title;
    private String subtitle;
    private String coverUrl;
    private String description;
    /** 1 上架 0 下架 */
    private Integer status;
    private LocalDateTime saleStart;
    private LocalDateTime saleEnd;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
