package com.travel.search;

import com.travel.config.EsProperties;
import com.travel.search.mapper.PoiIndexMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.geo.GeoPoint;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

/**
 * MySQL -> ES 的 POI 全量同步。
 * <p>
 * 按主键游标分页读取，每批 bulk 写入；重复执行按 id 幂等覆盖，不会产生重复文档。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PoiIndexSyncService {

    private static final DateTimeFormatter UPDATED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PoiIndexMapper poiIndexMapper;
    private final ElasticsearchOperations operations;
    private final EsProperties properties;

    public long fullSync() {
        IndexCoordinates index = IndexCoordinates.of(properties.getPoiIndex());
        long lastId = 0;
        long total = 0;
        while (true) {
            List<PoiIndexRow> rows = poiIndexMapper.selectBatch(lastId, properties.getSyncBatchSize());
            if (rows.isEmpty()) {
                break;
            }
            List<PoiDocument> documents = rows.stream().map(this::toDocument).toList();
            operations.save(documents, index);
            lastId = rows.get(rows.size() - 1).getId();
            total += documents.size();
            log.info("ES POI 同步中：lastId={}, 本批={}, 累计={}", lastId, documents.size(), total);
        }
        log.info("ES POI 全量同步完成：索引={}, 共 {} 条", properties.getPoiIndex(), total);
        return total;
    }

    /** 单个 POI 同步：已下架或不存在的直接删文档 */
    public void syncOne(Long poiId) {
        PoiIndexRow row = poiIndexMapper.selectOne(poiId);
        if (row == null) {
            delete(poiId);
            return;
        }
        operations.save(toDocument(row), IndexCoordinates.of(properties.getPoiIndex()));
    }

    public void delete(Long poiId) {
        operations.delete(String.valueOf(poiId), IndexCoordinates.of(properties.getPoiIndex()));
    }

    private PoiDocument toDocument(PoiIndexRow row) {
        PoiDocument document = new PoiDocument();
        document.setId(row.getId());
        document.setName(row.getName());
        document.setAddress(row.getAddress());
        document.setTags(splitTags(row.getTags()));
        document.setCategoryL1(row.getCategoryL1());
        document.setCategoryL2(row.getCategoryL2());
        document.setCategoryL3(row.getCategoryL3());
        document.setAdname(row.getAdname());
        document.setAdcode(row.getAdcode());
        document.setBusinessArea(row.getBusinessArea());
        document.setGeohash(row.getGeohash());
        document.setGroupKey(row.getGroupKey());
        document.setFeeType(row.getFeeType());
        document.setCategoryRank(row.getCategoryRank());
        document.setRating(row.getRating() == null ? null : row.getRating().doubleValue());
        document.setAvgCost(row.getAvgCost() == null ? null : row.getAvgCost().doubleValue());
        if (row.getLat() != null && row.getLng() != null) {
            document.setLocation(new GeoPoint(row.getLat().doubleValue(), row.getLng().doubleValue()));
        }
        document.setPlannable(row.getPlannable());
        document.setStatus(row.getStatus());
        document.setCoverUrl(row.getCoverUrl());
        document.setUpdatedAt(row.getUpdatedAt() == null
                ? null
                : row.getUpdatedAt().format(UPDATED_AT_FORMAT));
        return document;
    }

    private static List<String> splitTags(String tags) {
        if (tags == null || tags.isBlank()) {
            return List.of();
        }
        return Arrays.stream(tags.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .distinct()
                .toList();
    }
}
