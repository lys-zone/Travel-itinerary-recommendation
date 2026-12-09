package com.travel.trade.product.controller;

import com.travel.common.PageData;
import com.travel.common.Result;
import com.travel.trade.product.dto.ProductDetailVO;
import com.travel.trade.product.dto.ProductSummaryVO;
import com.travel.trade.product.service.ProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "支付商品")
@Validated
@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    @Operation(summary = "在售商品列表（按类型过滤，价格以分返回）")
    @GetMapping
    public Result<PageData<ProductSummaryVO>> list(
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "页码至少为 1") Integer page,
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "每页至少 1 条")
            @Max(value = 50, message = "每页最多 50 条") Integer size,
            @RequestParam(required = false)
            @Pattern(regexp = "UNLOCK|TICKET|PACKAGE",
                    message = "商品类型仅支持 UNLOCK/TICKET/PACKAGE") String type,
            @RequestParam(required = false)
            @Min(value = 1, message = "景点 ID 不合法") Long poiId) {
        return Result.ok(productService.list(page, size, type, poiId));
    }

    @Operation(summary = "商品详情（含在售 SKU）")
    @GetMapping("/{id}")
    public Result<ProductDetailVO> detail(@PathVariable Long id) {
        return Result.ok(productService.detail(id));
    }
}
