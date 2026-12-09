package com.travel.trade.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.product.entity.ProductSku;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ProductSkuMapper extends BaseMapper<ProductSku> {

    /** 原子扣减库存：库存不足或 SKU 已下架时影响行数为 0，由调用方抛 OUT_OF_STOCK */
    @Update("UPDATE product_sku SET stock = stock - #{quantity} "
            + "WHERE id = #{id} AND status = 1 AND stock >= #{quantity}")
    int decreaseStock(@Param("id") Long id, @Param("quantity") int quantity);

    /** 取消/关单时释放库存 */
    @Update("UPDATE product_sku SET stock = stock + #{quantity} WHERE id = #{id}")
    int increaseStock(@Param("id") Long id, @Param("quantity") int quantity);
}
