package com.travel.trade.order.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class OrderCreateRequest {

    @NotNull(message = "SKU 不能为空")
    private Long skuId;

    @NotNull(message = "购买数量不能为空")
    @Min(value = 1, message = "购买数量至少为 1")
    @Max(value = 99, message = "单次最多购买 99 件")
    private Integer quantity;

    /** 客户端幂等键，同一用户同一 token 只生成一笔订单 */
    @NotBlank(message = "clientToken 不能为空")
    @Size(max = 64, message = "clientToken 不能超过 64 字")
    private String clientToken;
}
