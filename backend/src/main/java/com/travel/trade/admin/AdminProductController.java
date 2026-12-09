package com.travel.trade.admin;

import com.travel.common.Result;
import com.travel.trade.product.dto.ProductSaveRequest;
import com.travel.trade.product.service.ProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端商品维护。
 * <p>
 * 鉴权由 SecurityConfig 统一拦截：/api/admin/** 需要 ROLE_ADMIN，
 * 普通用户访问返回 403（11002）。
 */
@Tag(name = "管理端-商品")
@RestController
@RequestMapping("/api/admin/products")
@RequiredArgsConstructor
public class AdminProductController {

    private final ProductService productService;

    @Operation(summary = "创建商品与 SKU")
    @PostMapping
    public Result<Long> create(@Valid @RequestBody ProductSaveRequest request) {
        return Result.ok(productService.create(request));
    }

    @Operation(summary = "更新商品与 SKU（携带 id 的 SKU 更新，未携带 id 的新增）")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id,
                               @Valid @RequestBody ProductSaveRequest request) {
        productService.update(id, request);
        return Result.ok(null);
    }
}
