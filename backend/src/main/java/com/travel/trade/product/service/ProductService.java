package com.travel.trade.product.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import com.travel.trade.product.dto.PoiTicketGroupVO;
import com.travel.trade.product.dto.ProductDetailVO;
import com.travel.trade.product.dto.ProductSaveRequest;
import com.travel.trade.product.dto.ProductSkuSaveRequest;
import com.travel.trade.product.dto.ProductSkuVO;
import com.travel.trade.product.dto.ProductSummaryVO;
import com.travel.trade.product.dto.TicketSkuVO;
import com.travel.trade.product.entity.Product;
import com.travel.trade.product.entity.ProductSku;
import com.travel.trade.product.mapper.ProductMapper;
import com.travel.trade.product.mapper.ProductSkuMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商品与 SKU。
 * <p>
 * 公开侧只返回上架且在售卖时间内的商品；管理侧可创建、更新商品与其 SKU。
 * 价格全程使用分（bigint），前端展示时再转元。
 */
@Service
@RequiredArgsConstructor
public class ProductService {

    private static final int MAX_PAGE_SIZE = 50;

    private final ProductMapper productMapper;
    private final ProductSkuMapper productSkuMapper;
    private final PoiMapper poiMapper;

    public PageData<ProductSummaryVO> list(int page, int size, String type, Long poiId) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        LocalDateTime now = LocalDateTime.now();

        LambdaQueryWrapper<Product> query = onSaleQuery(now);
        if (StringUtils.hasText(type)) {
            query.eq(Product::getType, type.trim());
        }
        if (poiId != null) {
            // 按 POI 过滤：先取该景点下有在售 SKU 的商品，避免全表扫描（product_sku.poi_id 有索引）
            List<Long> productIds = productSkuMapper.selectList(new LambdaQueryWrapper<ProductSku>()
                            .select(ProductSku::getProductId)
                            .eq(ProductSku::getPoiId, poiId)
                            .eq(ProductSku::getStatus, 1))
                    .stream()
                    .map(ProductSku::getProductId)
                    .distinct()
                    .toList();
            if (productIds.isEmpty()) {
                return new PageData<>(0, safePage, safeSize, List.of());
            }
            query.in(Product::getId, productIds);
        }
        long total = productMapper.selectCount(query);
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }

        query.orderByDesc(Product::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize);
        List<Product> products = productMapper.selectList(query);
        Map<Long, List<ProductSku>> skuMap = loadSkus(products.stream().map(Product::getId).toList(),
                true);

        List<ProductSummaryVO> items = products.stream()
                .map(product -> toSummary(product, skuMap.getOrDefault(product.getId(), List.of()),
                        poiId))
                .toList();
        return new PageData<>(total, safePage, safeSize, items);
    }

    /**
     * 下单前校验：SKU 存在且上架、商品在售。
     * 返回商品与 SKU 快照，金额由调用方按 sku.priceCent 计算。
     */
    public PurchasableSku requirePurchasable(Long skuId) {
        ProductSku sku = productSkuMapper.selectById(skuId);
        if (sku == null || !Integer.valueOf(1).equals(sku.getStatus())) {
            throw new BizException(ErrorCode.SKU_NOT_FOUND);
        }
        Product product = productMapper.selectById(sku.getProductId());
        if (product == null) {
            throw new BizException(ErrorCode.PRODUCT_NOT_FOUND);
        }
        requireOnSale(product);
        return new PurchasableSku(product, sku);
    }

    public record PurchasableSku(Product product, ProductSku sku) {
    }

    /**
     * 按景点汇总在售门票 SKU（行程页使用）。
     * 仅返回商品在售、SKU 上架的条目，按传入的 poiIds 顺序分组，无票的景点不返回。
     */
    public List<PoiTicketGroupVO> ticketsByPoiIds(List<Long> poiIds) {
        List<Long> orderedIds = poiIds == null ? List.of()
                : poiIds.stream().filter(Objects::nonNull).distinct().toList();
        if (orderedIds.isEmpty()) {
            return List.of();
        }
        List<ProductSku> skus = productSkuMapper.selectList(new LambdaQueryWrapper<ProductSku>()
                .in(ProductSku::getPoiId, orderedIds)
                .eq(ProductSku::getStatus, 1)
                .orderByAsc(ProductSku::getPriceCent)
                .orderByAsc(ProductSku::getId));
        if (skus.isEmpty()) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now();
        Map<Long, Product> productMap = productMapper.selectBatchIds(
                        skus.stream().map(ProductSku::getProductId).distinct().toList())
                .stream()
                .filter(product -> isOnSale(product, now))
                .collect(Collectors.toMap(Product::getId, product -> product));
        Map<Long, Poi> poiMap = poiMapper.selectBatchIds(orderedIds).stream()
                .collect(Collectors.toMap(Poi::getId, poi -> poi));
        Map<Long, List<ProductSku>> grouped = skus.stream()
                .filter(sku -> productMap.containsKey(sku.getProductId()))
                .collect(Collectors.groupingBy(ProductSku::getPoiId, LinkedHashMap::new,
                        Collectors.toList()));

        List<PoiTicketGroupVO> groups = new ArrayList<>();
        for (Long poiId : orderedIds) {
            List<ProductSku> poiSkus = grouped.get(poiId);
            if (poiSkus == null || poiSkus.isEmpty()) {
                continue;
            }
            PoiTicketGroupVO group = new PoiTicketGroupVO();
            group.setPoiId(poiId);
            Poi poi = poiMap.get(poiId);
            group.setPoiName(poi == null ? null : poi.getName());
            group.setSkus(poiSkus.stream()
                    .map(sku -> toTicketSku(sku, productMap.get(sku.getProductId())))
                    .toList());
            groups.add(group);
        }
        return groups;
    }

    /** 按权益编码查找在售的 UNLOCK 商品，用于「解锁深度攻略」入口；无则返回 null */
    public Long findUnlockProductId(String entitlementCode) {
        if (!StringUtils.hasText(entitlementCode)) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        return productMapper.selectList(new LambdaQueryWrapper<Product>()
                        .eq(Product::getType, "UNLOCK")
                        .eq(Product::getEntitlementCode, entitlementCode)
                        .eq(Product::getStatus, 1)
                        .orderByAsc(Product::getId)
                        .last("LIMIT 5"))
                .stream()
                .filter(product -> isOnSale(product, now))
                .map(Product::getId)
                .findFirst()
                .orElse(null);
    }

    private static TicketSkuVO toTicketSku(ProductSku sku, Product product) {
        TicketSkuVO vo = new TicketSkuVO();
        vo.setProductId(product.getId());
        vo.setProductTitle(product.getTitle());
        vo.setSkuId(sku.getId());
        vo.setName(sku.getName());
        vo.setPriceCent(sku.getPriceCent());
        vo.setStock(sku.getStock());
        vo.setLimitPerUser(sku.getLimitPerUser());
        return vo;
    }

    private static boolean isOnSale(Product product, LocalDateTime now) {
        if (!Integer.valueOf(1).equals(product.getStatus())) {
            return false;
        }
        if (product.getSaleStart() != null && product.getSaleStart().isAfter(now)) {
            return false;
        }
        return product.getSaleEnd() == null || !product.getSaleEnd().isBefore(now);
    }

    public ProductDetailVO detail(Long id) {
        Product product = productMapper.selectById(id);
        if (product == null) {
            throw new BizException(ErrorCode.PRODUCT_NOT_FOUND);
        }
        requireOnSale(product);

        List<ProductSku> skus = loadSkus(List.of(id), true).getOrDefault(id, List.of());
        ProductDetailVO vo = new ProductDetailVO();
        vo.setId(product.getId());
        vo.setType(product.getType());
        vo.setTitle(product.getTitle());
        vo.setSubtitle(product.getSubtitle());
        vo.setCoverUrl(product.getCoverUrl());
        vo.setDescription(product.getDescription());
        vo.setSaleStart(product.getSaleStart());
        vo.setSaleEnd(product.getSaleEnd());
        vo.setSkus(skus.stream().map(this::toSkuVO).toList());
        return vo;
    }

    @Transactional
    public Long create(ProductSaveRequest request) {
        validateSaleWindow(request);
        validatePois(request.getSkus());

        Product product = new Product();
        product.setType(request.getType());
        product.setTitle(request.getTitle().trim());
        product.setSubtitle(trimToNull(request.getSubtitle()));
        product.setCoverUrl(trimToNull(request.getCoverUrl()));
        product.setDescription(request.getDescription());
        product.setStatus(request.getStatus() == null ? 1 : request.getStatus());
        product.setSaleStart(request.getSaleStart());
        product.setSaleEnd(request.getSaleEnd());
        productMapper.insert(product);

        for (ProductSkuSaveRequest skuRequest : request.getSkus()) {
            productSkuMapper.insert(newSku(product.getId(), skuRequest));
        }
        return product.getId();
    }

    @Transactional
    public void update(Long id, ProductSaveRequest request) {
        Product product = productMapper.selectById(id);
        if (product == null) {
            throw new BizException(ErrorCode.PRODUCT_NOT_FOUND);
        }
        validateSaleWindow(request);
        validatePois(request.getSkus());

        // 使用 set 显式写入可空字段，保证 subtitle/coverUrl/saleEnd 可以被清空
        productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, id)
                .set(Product::getType, request.getType())
                .set(Product::getTitle, request.getTitle().trim())
                .set(Product::getSubtitle, trimToNull(request.getSubtitle()))
                .set(Product::getCoverUrl, trimToNull(request.getCoverUrl()))
                .set(Product::getDescription, request.getDescription())
                .set(Product::getStatus, request.getStatus() == null ? 1 : request.getStatus())
                .set(Product::getSaleStart, request.getSaleStart())
                .set(Product::getSaleEnd, request.getSaleEnd()));

        for (ProductSkuSaveRequest skuRequest : request.getSkus()) {
            if (skuRequest.getId() == null) {
                productSkuMapper.insert(newSku(id, skuRequest));
                continue;
            }
            ProductSku existing = productSkuMapper.selectById(skuRequest.getId());
            if (existing == null || !Objects.equals(existing.getProductId(), id)) {
                throw new BizException(ErrorCode.SKU_NOT_FOUND);
            }
            productSkuMapper.update(null, new LambdaUpdateWrapper<ProductSku>()
                    .eq(ProductSku::getId, skuRequest.getId())
                    .set(ProductSku::getName, skuRequest.getName().trim())
                    .set(ProductSku::getPriceCent, skuRequest.getPriceCent())
                    .set(ProductSku::getStock, skuRequest.getStock())
                    .set(ProductSku::getLimitPerUser,
                            skuRequest.getLimitPerUser() == null ? 1 : skuRequest.getLimitPerUser())
                    .set(ProductSku::getPoiId, skuRequest.getPoiId())
                    .set(ProductSku::getValidDays, skuRequest.getValidDays())
                    .set(ProductSku::getStatus, skuRequest.getStatus() == null ? 1 : skuRequest.getStatus()));
        }
    }

    private static LambdaQueryWrapper<Product> onSaleQuery(LocalDateTime now) {
        return new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .and(w -> w.isNull(Product::getSaleStart).or().le(Product::getSaleStart, now))
                .and(w -> w.isNull(Product::getSaleEnd).or().ge(Product::getSaleEnd, now));
    }

    private static void requireOnSale(Product product) {
        if (!Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException(ErrorCode.PRODUCT_OFF_SHELF);
        }
        LocalDateTime now = LocalDateTime.now();
        if (product.getSaleStart() != null && product.getSaleStart().isAfter(now)) {
            throw new BizException(ErrorCode.PRODUCT_OFF_SHELF, "商品尚未开售");
        }
        if (product.getSaleEnd() != null && product.getSaleEnd().isBefore(now)) {
            throw new BizException(ErrorCode.PRODUCT_OFF_SHELF, "商品已结束售卖");
        }
    }

    private Map<Long, List<ProductSku>> loadSkus(List<Long> productIds, boolean onlyEnabled) {
        if (productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        LambdaQueryWrapper<ProductSku> query = new LambdaQueryWrapper<ProductSku>()
                .in(ProductSku::getProductId, productIds);
        if (onlyEnabled) {
            query.eq(ProductSku::getStatus, 1);
        }
        query.orderByAsc(ProductSku::getPriceCent).orderByAsc(ProductSku::getId);
        return productSkuMapper.selectList(query).stream()
                .collect(Collectors.groupingBy(ProductSku::getProductId));
    }

    private ProductSummaryVO toSummary(Product product, List<ProductSku> skus, Long poiIdFilter) {
        ProductSummaryVO vo = new ProductSummaryVO();
        vo.setId(product.getId());
        vo.setType(product.getType());
        vo.setTitle(product.getTitle());
        vo.setSubtitle(product.getSubtitle());
        vo.setCoverUrl(product.getCoverUrl());
        vo.setSaleStart(product.getSaleStart());
        vo.setSaleEnd(product.getSaleEnd());
        vo.setSkuCount(skus.size());
        // 按 POI 过滤时，价格与 poiId 只取该景点下的 SKU，避免多景点商品展示串价
        List<ProductSku> pricedSkus = poiIdFilter == null ? skus
                : skus.stream().filter(sku -> Objects.equals(sku.getPoiId(), poiIdFilter)).toList();
        vo.setPoiId(poiIdFilter != null ? poiIdFilter
                : skus.stream()
                        .map(ProductSku::getPoiId)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null));
        vo.setMinPriceCent(pricedSkus.stream()
                .map(ProductSku::getPriceCent)
                .filter(Objects::nonNull)
                .min(Long::compareTo)
                .orElse(null));
        return vo;
    }

    private ProductSkuVO toSkuVO(ProductSku sku) {
        ProductSkuVO vo = new ProductSkuVO();
        vo.setId(sku.getId());
        vo.setName(sku.getName());
        vo.setPriceCent(sku.getPriceCent());
        vo.setStock(sku.getStock());
        vo.setLimitPerUser(sku.getLimitPerUser());
        vo.setPoiId(sku.getPoiId());
        vo.setValidDays(sku.getValidDays());
        vo.setStatus(sku.getStatus());
        return vo;
    }

    private static ProductSku newSku(Long productId, ProductSkuSaveRequest request) {
        ProductSku sku = new ProductSku();
        sku.setProductId(productId);
        sku.setName(request.getName().trim());
        sku.setPriceCent(request.getPriceCent());
        sku.setStock(request.getStock());
        sku.setLimitPerUser(request.getLimitPerUser() == null ? 1 : request.getLimitPerUser());
        sku.setPoiId(request.getPoiId());
        sku.setValidDays(request.getValidDays());
        sku.setStatus(request.getStatus() == null ? 1 : request.getStatus());
        return sku;
    }

    private static void validateSaleWindow(ProductSaveRequest request) {
        if (request.getSaleStart() != null && request.getSaleEnd() != null
                && request.getSaleStart().isAfter(request.getSaleEnd())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "售卖开始时间不能晚于结束时间");
        }
    }

    private void validatePois(List<ProductSkuSaveRequest> skus) {
        Set<Long> poiIds = skus.stream()
                .map(ProductSkuSaveRequest::getPoiId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (poiIds.isEmpty()) {
            return;
        }
        Map<Long, Poi> poiMap = poiMapper.selectBatchIds(poiIds).stream()
                .collect(Collectors.toMap(Poi::getId, poi -> poi));
        boolean valid = poiIds.stream().allMatch(poiId -> {
            Poi poi = poiMap.get(poiId);
            return poi != null && Integer.valueOf(1).equals(poi.getStatus());
        });
        if (!valid) {
            throw new BizException(ErrorCode.INVALID_PARAM, "关联的 POI 不存在或已下架");
        }
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
