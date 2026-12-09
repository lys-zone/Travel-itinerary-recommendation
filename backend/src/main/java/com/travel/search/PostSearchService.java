package com.travel.search;

import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import com.travel.common.PageData;
import com.travel.community.dto.PostSummaryVO;
import com.travel.config.EsProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 帖子关键词检索（ES）。
 * <p>
 * 只在关键词非空时启用；排序与 MySQL 版保持一致：latest 按创建时间，hot 按点赞/评论/时间。
 * 任何异常由 {@link EsQueryExecutor} 统一回落 MySQL LIKE 查询。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostSearchService {

    private static final DateTimeFormatter CREATED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ElasticsearchOperations operations;
    private final EsProperties properties;

    public PageData<PostSummaryVO> searchOnEs(String keyword, String sort, Long poiId,
                                              int page, int size) {
        BoolQuery.Builder bool = new BoolQuery.Builder();
        bool.filter(f -> f.term(t -> t.field("status").value(1L)));
        if (poiId != null) {
            bool.filter(f -> f.term(t -> t.field("poi_ids").value(poiId)));
        }
        bool.must(m -> m.multiMatch(mm -> mm
                .fields("title^3", "content^1", "poi_names^1")
                .query(keyword.trim())
                .type(TextQueryType.BestFields)
                .operator(Operator.And)));

        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(Query.of(q -> q.bool(bool.build())))
                .withSort(buildSort(sort))
                .withPageable(PageRequest.of(page - 1, size))
                .withTrackTotalHits(true)
                .build();
        SearchHits<PostDocument> hits = operations.search(
                nativeQuery, PostDocument.class, IndexCoordinates.of(properties.getPostIndex()));
        List<PostSummaryVO> list = hits.getSearchHits().stream()
                .map(hit -> toVo(hit.getContent()))
                .toList();
        return new PageData<>(hits.getTotalHits(), page, size, list);
    }

    private List<SortOptions> buildSort(String sort) {
        List<SortOptions> sorts = new ArrayList<>();
        if ("hot".equals(sort)) {
            sorts.add(SortOptions.of(s -> s.field(f -> f.field("like_count").order(SortOrder.Desc))));
            sorts.add(SortOptions.of(s -> s.field(f -> f.field("comment_count").order(SortOrder.Desc))));
        }
        sorts.add(SortOptions.of(s -> s.field(f -> f.field("created_at").order(SortOrder.Desc))));
        sorts.add(SortOptions.of(s -> s.field(f -> f.field("id").order(SortOrder.Desc))));
        return sorts;
    }

    private PostSummaryVO toVo(PostDocument document) {
        PostSummaryVO vo = new PostSummaryVO();
        vo.setId(document.getId());
        vo.setUserId(document.getAuthorId());
        vo.setAuthorNickname(document.getAuthorNickname());
        vo.setAuthorAvatar(document.getAuthorAvatar());
        vo.setTitle(document.getTitle());
        vo.setCoverUrl(document.getCoverUrl());
        vo.setLikeCount(document.getLikeCount());
        vo.setCommentCount(document.getCommentCount());
        vo.setViewCount(document.getViewCount());
        vo.setCreatedAt(parseCreatedAt(document.getCreatedAt()));
        vo.setPoiNames(document.getPoiNames() == null ? List.of() : document.getPoiNames());
        return vo;
    }

    private static LocalDateTime parseCreatedAt(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value, CREATED_AT_FORMAT);
        } catch (Exception e) {
            return null;
        }
    }
}
