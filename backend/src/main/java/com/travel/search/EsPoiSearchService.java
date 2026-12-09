package com.travel.search;

import co.elastic.clients.elasticsearch._types.DistanceUnit;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.FieldValueFactorModifier;
import co.elastic.clients.elasticsearch._types.query_dsl.FunctionBoostMode;
import co.elastic.clients.elasticsearch._types.query_dsl.FunctionScoreMode;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import com.travel.common.PageData;
import com.travel.config.EsProperties;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * ES 版 POI 检索。
 * <p>
 * 关键词使用 multi_match + function_score，过滤条件与旧 SQL 对齐；
 * 任何异常由 {@link EsQueryExecutor} 回落到 {@link MysqlPoiSearchService}。
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class EsPoiSearchService implements PoiSearchService {

    private final ElasticsearchOperations operations;
    private final EsProperties properties;
    private final EsQueryExecutor esQueryExecutor;
    private final MysqlPoiSearchService mysqlPoiSearchService;

    @Override
    public PageData<PoiVO> search(PoiSearchQuery query) {
        return esQueryExecutor.execute("POI 搜索",
                () -> doSearch(query),
                () -> mysqlPoiSearchService.search(query));
    }

    @Override
    public List<PoiVO> nearby(Long excludeId, PoiSearchQuery query, int limit) {
        return esQueryExecutor.execute("POI 周边",
                () -> doNearby(excludeId, query, limit),
                () -> mysqlPoiSearchService.nearby(excludeId, query, limit));
    }

    /**
     * 推荐兜底专用：只走 ES，不在这里回落。
     * 调用方通过 EsQueryExecutor 统一控制超时，并记录 search_backend。
     */
    public PageData<PoiVO> searchOnEs(PoiSearchQuery query) {
        return doSearch(query);
    }

    private PageData<PoiVO> doSearch(PoiSearchQuery query) {
        Query baseQuery = buildQuery(query, null);
        Query finalQuery = isRatingSort(query) && hasKeyword(query) ? withRatingBoost(baseQuery) : baseQuery;
        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(finalQuery)
                .withSort(buildSort(query))
                .withPageable(PageRequest.of(query.getPage() - 1, query.getSize()))
                .withTrackTotalHits(true)
                .build();
        SearchHits<PoiDocument> hits = operations.search(
                nativeQuery, PoiDocument.class, IndexCoordinates.of(properties.getPoiIndex()));
        List<PoiVO> list = hits.getSearchHits().stream()
                .map(hit -> toVo(hit.getContent(), query))
                .toList();
        return new PageData<>(hits.getTotalHits(), query.getPage(), query.getSize(), list);
    }

    private List<PoiVO> doNearby(Long excludeId, PoiSearchQuery query, int limit) {
        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(buildQuery(query, excludeId))
                .withSort(buildSort(query))
                .withPageable(PageRequest.of(0, limit))
                .withTrackTotalHits(false)
                .build();
        SearchHits<PoiDocument> hits = operations.search(
                nativeQuery, PoiDocument.class, IndexCoordinates.of(properties.getPoiIndex()));
        return hits.getSearchHits().stream()
                .map(hit -> toVo(hit.getContent(), query))
                .toList();
    }

    private Query buildQuery(PoiSearchQuery query, Long excludeId) {
        BoolQuery.Builder bool = new BoolQuery.Builder();
        bool.filter(f -> f.term(t -> t.field("status").value(1L)));
        if (query.getPlannable() != null) {
            bool.filter(f -> f.term(t -> t.field("plannable").value(query.getPlannable().longValue())));
        }
        if (hasText(query.getCategory())) {
            bool.filter(f -> f.term(t -> t.field("category_l1").value(query.getCategory())));
        }
        if (hasText(query.getAdcode())) {
            bool.filter(f -> f.term(t -> t.field("adcode").value(query.getAdcode())));
        }
        if (excludeId != null) {
            bool.mustNot(m -> m.term(t -> t.field("id").value(excludeId)));
        }
        if (query.getLng() != null && query.getLat() != null && query.getRadius() != null) {
            double lat = query.getLat().doubleValue();
            double lng = query.getLng().doubleValue();
            bool.filter(f -> f.geoDistance(g -> g
                    .field("location")
                    .distance(query.getRadius() + "m")
                    .location(l -> l.latlon(ll -> ll.lat(lat).lon(lng)))));
        }
        String keyword = query.getKeyword() == null ? "" : query.getKeyword().trim();
        if (!keyword.isEmpty()) {
            bool.must(m -> m.multiMatch(mm -> mm
                    .fields("name^3", "tags^2", "address^1", "business_area^1")
                    .query(keyword)
                    .type(TextQueryType.BestFields)
                    .operator(Operator.And)));
        } else {
            bool.must(m -> m.matchAll(ma -> ma));
        }
        return Query.of(q -> q.bool(bool.build()));
    }

    private Query withRatingBoost(Query baseQuery) {
        return Query.of(q -> q.functionScore(fs -> fs
                .query(baseQuery)
                .functions(f -> f.fieldValueFactor(fv -> fv
                        .field("rating")
                        .factor(0.5)
                        .modifier(FieldValueFactorModifier.Log1p)
                        .missing(1.0)))
                .scoreMode(FunctionScoreMode.Sum)
                .boostMode(FunctionBoostMode.Multiply)));
    }

    private List<SortOptions> buildSort(PoiSearchQuery query) {
        if ("distance".equals(query.getSort()) && query.getLng() != null && query.getLat() != null) {
            double lat = query.getLat().doubleValue();
            double lng = query.getLng().doubleValue();
            return List.of(
                    SortOptions.of(s -> s.geoDistance(g -> g
                            .field("location")
                            .location(l -> l.latlon(ll -> ll.lat(lat).lon(lng)))
                            .order(SortOrder.Asc)
                            .unit(DistanceUnit.Meters))),
                    SortOptions.of(s -> s.field(f -> f.field("rating").order(SortOrder.Desc))),
                    SortOptions.of(s -> s.field(f -> f.field("id").order(SortOrder.Asc))));
        }
        if ("id".equals(query.getSort())) {
            return List.of(SortOptions.of(s -> s.field(f -> f.field("id").order(SortOrder.Asc))));
        }
        List<SortOptions> sorts = new ArrayList<>();
        if (hasKeyword(query)) {
            sorts.add(SortOptions.of(s -> s.field(f -> f.field("_score").order(SortOrder.Desc))));
        }
        // 与 MySQL categoryOrder 对齐：景点 > 文化场馆 > 餐饮 > 购物 > 住宿 > 其他
        sorts.add(SortOptions.of(s -> s.field(f -> f.field("category_rank").order(SortOrder.Asc))));
        sorts.add(SortOptions.of(s -> s.field(f -> f.field("rating").order(SortOrder.Desc))));
        sorts.add(SortOptions.of(s -> s.field(f -> f.field("id").order(SortOrder.Asc))));
        return sorts;
    }

    private PoiVO toVo(PoiDocument document, PoiSearchQuery query) {
        PoiVO vo = new PoiVO();
        vo.setId(document.getId());
        vo.setName(document.getName());
        vo.setCategoryL1(document.getCategoryL1());
        vo.setCategoryL2(document.getCategoryL2());
        vo.setCategoryL3(document.getCategoryL3());
        vo.setAdname(document.getAdname());
        vo.setAddress(document.getAddress());
        vo.setBusinessArea(document.getBusinessArea());
        vo.setRating(document.getRating() == null ? null : BigDecimal.valueOf(document.getRating()));
        vo.setAvgCost(document.getAvgCost() == null ? null : BigDecimal.valueOf(document.getAvgCost()));
        if (document.getLocation() != null) {
            vo.setLng(BigDecimal.valueOf(document.getLocation().getLon()));
            vo.setLat(BigDecimal.valueOf(document.getLocation().getLat()));
            if (query.getLng() != null && query.getLat() != null) {
                vo.setDistance(haversine(
                        query.getLat().doubleValue(),
                        query.getLng().doubleValue(),
                        document.getLocation().getLat(),
                        document.getLocation().getLon()));
            }
        }
        vo.setGeohash(document.getGeohash());
        vo.setGroupKey(document.getGroupKey());
        vo.setPlannable(document.getPlannable());
        vo.setFeeType(document.getFeeType());
        vo.setCoverUrl(document.getCoverUrl());
        return vo;
    }

    private static boolean isRatingSort(PoiSearchQuery query) {
        return query.getSort() == null || "rating".equals(query.getSort());
    }

    private static boolean hasKeyword(PoiSearchQuery query) {
        return query.getKeyword() != null && !query.getKeyword().isBlank();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /** Haversine 球面距离，返回米，保留 1 位小数，与旧 SQL 的 ROUND(...,1) 对齐 */
    private static double haversine(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.asin(Math.sqrt(a));
        return Math.round(6_371_000.0 * c * 10.0) / 10.0;
    }
}
