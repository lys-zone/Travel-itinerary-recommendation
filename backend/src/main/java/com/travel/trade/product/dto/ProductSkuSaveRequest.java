package com.travel.trade.product.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ProductSkuSaveRequest {

    /** 为空表示新增 SKU；有值表示更新已有 SKU */
    private Long id;

    @NotBlank(message = "SKU 名称不能为空")
    @Size(max = 100, message = "SKU 名称不能超过 100 字")
    private String name;

    @NotNull(message = "SKU 价格不能为空")
    @Min(value = 1, message = "SKU 价格至少为 1 分")
    private Long priceCent;

    @NotNull(message = "SKU 库存不能为空")
    @Min(value = 0, message = "SKU 库存不能为负数")
    private Integer stock;

    @Min(value = 1, message = "每人限购至少为 1")
    private Integer limitPerUser = 1;

    private Long poiId;

    @Min(value = 1, message = "有效天数至少为 1")
    private Integer validDays;

    @Min(value = 0, message = "状态仅支持 0 或 1")
    @Max(value = 1, message = "状态仅支持 0 或 1")
    private Integer status = 1;
}
