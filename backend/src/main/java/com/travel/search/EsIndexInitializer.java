package com.travel.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import com.travel.config.EsProperties;
import com.travel.search.mapper.PoiIndexMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ES 索引初始化与全量同步入口。
 * <p>
 * 启动后尝试创建 POI / 帖子索引并同步；失败只记录日志，60 秒后重试，
 * 不阻塞后端启动，也不让 ES 成为强依赖。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.es", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EsIndexInitializer {

    private final ElasticsearchClient client;
    private final EsProperties properties;
    private final PoiIndexMapper poiIndexMapper;
    private final PoiIndexSyncService poiIndexSyncService;
    private final PostIndexSyncService postIndexSyncService;

    private final AtomicBoolean initialized = new AtomicBoolean(false);

    @Scheduled(initialDelay = 5_000, fixedDelay = 60_000)
    public void bootstrap() {
        if (initialized.get()) {
            return;
        }
        boolean poiReady = bootstrapPoi();
        boolean postReady = bootstrapPost();
        if (poiReady && postReady) {
            initialized.set(true);
        }
    }

    private boolean bootstrapPoi() {
        try {
            createIndexIfNeeded(properties.getPoiIndex(), "es/poi_v1_ik.json", "es/poi_v1.json");
            long expected = poiIndexMapper.countActive();
            long actual = client.count(c -> c.index(properties.getPoiIndex())).count();
            if (actual < expected) {
                poiIndexSyncService.fullSync();
            } else {
                log.info("ES POI 索引已是最新：index={}, 文档数={}", properties.getPoiIndex(), actual);
            }
            return true;
        } catch (Exception e) {
            log.warn("Elasticsearch POI 初始化失败，60 秒后重试：{}", e.getMessage());
            return false;
        }
    }

    private boolean bootstrapPost() {
        try {
            createIndexIfNeeded(properties.getPostIndex(), "es/post_v1_ik.json", "es/post_v1.json");
            long expected = postIndexSyncService.countActive();
            long actual = client.count(c -> c.index(properties.getPostIndex())).count();
            if (actual < expected) {
                postIndexSyncService.fullSync();
            } else {
                log.info("ES 帖子索引已是最新：index={}, 文档数={}", properties.getPostIndex(), actual);
            }
            return true;
        } catch (Exception e) {
            log.warn("Elasticsearch 帖子索引初始化失败，60 秒后重试：{}", e.getMessage());
            return false;
        }
    }

    private void createIndexIfNeeded(String index, String ikMappingPath, String standardMappingPath)
            throws Exception {
        boolean exists = client.indices().exists(e -> e.index(index)).value();
        if (exists) {
            return;
        }
        try {
            String ikMapping = read(ikMappingPath);
            client.indices().create(c -> c.index(index).withJson(new StringReader(ikMapping)));
            log.info("ES 索引创建成功（IK 分词）：{}", index);
        } catch (ElasticsearchException e) {
            log.warn("IK 分词不可用，改用 standard 分词创建索引 {}：{}", index, e.getMessage());
            String standardMapping = read(standardMappingPath);
            client.indices().create(c -> c.index(index).withJson(new StringReader(standardMapping)));
            log.info("ES 索引创建成功（standard 分词）：{}", index);
        }
    }

    private static String read(String path) throws Exception {
        ClassPathResource resource = new ClassPathResource(path);
        return StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
    }
}
