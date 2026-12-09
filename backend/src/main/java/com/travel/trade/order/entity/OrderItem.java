package com.travel.trade.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 订单明细。商品标题、SKU 名称与单价均为下单快照，后续商品改价不影响历史订单。
 */
@Data
@TableName("order_item")
public class OrderItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;
    private Long productId;
    private Long skuId;
    private String productTitle;
    private String skuName;
    private Long poiId;
    private Long unitPriceCent;
    private Integer quantity;
    private Long totalCent;
    private String snapshotJson;
}
