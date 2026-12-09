package com.travel.trade.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 多明细下单：一次提交多个 SKU，金额由服务端逐项重算并汇总。
 */
@Data
public class OrderBatchCreateRequest {

    @NotEmpty(message = "订单明细不能为空")
    @Size(max = 10, message = "单笔订单最多 10 个明细")
    @Valid
    private List<Item> items;

    /** 客户端幂等键，同一用户同一 token 只生成一笔订单 */
    @NotBlank(message = "clientToken 不能为空")
    @Size(max = 64, message = "clientToken 不能超过 64 字")
    private String clientToken;

    @Data
    public static class Item {

        @NotNull(message = "SKU 不能为空")
        private Long skuId;

        @NotNull(message = "购买数量不能为空")
        @Min(value = 1, message = "购买数量至少为 1")
        @Max(value = 99, message = "单次最多购买 99 件")
        private Integer quantity;
    }
}
