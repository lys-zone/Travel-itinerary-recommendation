package com.travel.trade.product.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Data
public class ProductSaveRequest {

    @NotBlank(message = "商品类型不能为空")
    @Pattern(regexp = "UNLOCK|TICKET|PACKAGE", message = "商品类型仅支持 UNLOCK/TICKET/PACKAGE")
    private String type;

    @NotBlank(message = "商品标题不能为空")
    @Size(max = 100, message = "商品标题不能超过 100 字")
    private String title;

    @Size(max = 200, message = "副标题不能超过 200 字")
    private String subtitle;

    @Size(max = 512, message = "封面地址不能超过 512 字")
    private String coverUrl;

    private String description;

    @Min(value = 0, message = "状态仅支持 0 或 1")
    @Max(value = 1, message = "状态仅支持 0 或 1")
    private Integer status = 1;

    private LocalDateTime saleStart;

    private LocalDateTime saleEnd;

    @Valid
    @NotEmpty(message = "至少需要一个 SKU")
    private List<ProductSkuSaveRequest> skus = new ArrayList<>();
}
