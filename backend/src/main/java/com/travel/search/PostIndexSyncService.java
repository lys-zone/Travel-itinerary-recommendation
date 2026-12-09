package com.travel.search;

import com.travel.config.EsProperties;
import com.travel.search.mapper.PostIndexMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * MySQL -> ES 的帖子索引同步。
 * <p>
 * 全量同步按主键游标分页；单帖同步在事务提交后异步执行，失败只记日志，
 * 不影响发帖/编辑/删除本身。ES 关闭或不可用时整个同步链路自动跳过。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostIndexSyncService {

    private static final DateTimeFormatter CREATED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PostIndexMapper postIndexMapper;
    private final ElasticsearchOperations operations;
    private final EsProperties properties;

    public long fullSync() {
        IndexCoordinates index = IndexCoordinates.of(properties.getPostIndex());
        long lastId = 0;
        long total = 0;
        while (true) {
            List<PostIndexRow> rows = postIndexMapper.selectBatch(lastId, properties.getSyncBatchSize());
            if (rows.isEmpty()) {
                break;
            }
            List<PostDocument> documents = rows.stream().map(this::toDocument).toList();
            operations.save(documents, index);
            lastId = rows.get(rows.size() - 1).getId();
            total += documents.size();
        }
        log.info("ES 帖子全量同步完成：索引={}, 共 {} 条", properties.getPostIndex(), total);
        return total;
    }

    public long countActive() {
        return postIndexMapper.countActive();
    }

    /** 单帖同步：已删除或不可见的帖子直接删除文档 */
    public void syncOne(Long postId) {
        if (!properties.isEnabled()) {
            return;
        }
        PostIndexRow row = postIndexMapper.selectOne(postId);
        if (row == null) {
            delete(postId);
            return;
        }
        operations.save(toDocument(row), IndexCoordinates.of(properties.getPostIndex()));
    }

    public void delete(Long postId) {
        if (!properties.isEnabled()) {
            return;
        }
        operations.delete(String.valueOf(postId), IndexCoordinates.of(properties.getPostIndex()));
    }

    @Async
    public void syncOneAsync(Long postId) {
        try {
            syncOne(postId);
        } catch (Exception e) {
            log.warn("帖子索引同步失败，已忽略：postId={}, error={}", postId, e.getMessage());
        }
    }

    @Async
    public void deleteAsync(Long postId) {
        try {
            delete(postId);
        } catch (Exception e) {
            log.warn("帖子索引删除失败，已忽略：postId={}, error={}", postId, e.getMessage());
        }
    }

    private PostDocument toDocument(PostIndexRow row) {
        PostDocument document = new PostDocument();
        document.setId(row.getId());
        document.setTitle(row.getTitle());
        document.setContent(row.getContent());
        document.setAuthorId(row.getAuthorId());
        document.setAuthorNickname(row.getAuthorNickname());
        document.setAuthorAvatar(row.getAuthorAvatar());
        document.setCoverUrl(row.getCoverUrl());
        document.setPoiIds(splitLongs(row.getPoiIds()));
        document.setPoiNames(splitStrings(row.getPoiNames()));
        document.setLikeCount(row.getLikeCount());
        document.setCommentCount(row.getCommentCount());
        document.setViewCount(row.getViewCount());
        document.setStatus(row.getStatus());
        document.setCreatedAt(row.getCreatedAt() == null ? null : row.getCreatedAt().format(CREATED_AT_FORMAT));
        return document;
    }

    private static List<Long> splitLongs(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .map(Long::valueOf)
                .toList();
    }

    private static List<String> splitStrings(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .distinct()
                .toList();
    }
}
