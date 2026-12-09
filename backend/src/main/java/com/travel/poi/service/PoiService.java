package com.travel.poi.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.poi.dto.PoiDetailVO;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiUserStateVO;
import com.travel.poi.dto.PoiVO;
import com.travel.poi.entity.Poi;
import com.travel.poi.entity.PoiHours;
import com.travel.poi.entity.PoiPhoto;
import com.travel.poi.entity.PoiTag;
import com.travel.poi.mapper.PoiHoursMapper;
import com.travel.poi.mapper.PoiMapper;
import com.travel.poi.mapper.PoiPhotoMapper;
import com.travel.poi.mapper.PoiTagMapper;
import com.travel.search.PoiSearchService;
import com.travel.user.entity.UserFavorite;
import com.travel.user.entity.UserRating;
import com.travel.user.mapper.UserFavoriteMapper;
import com.travel.user.mapper.UserRatingMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
public class PoiService {

    private static final String DETAIL_KEY_PREFIX = "poi:detail:v3:";
    /** 空值占位，用于防止缓存穿透 */
    private static final String NULL_PLACEHOLDER = "NULL";

    private final PoiMapper poiMapper;
    private final PoiTagMapper poiTagMapper;
    private final PoiPhotoMapper poiPhotoMapper;
    private final PoiHoursMapper poiHoursMapper;
    private final UserFavoriteMapper userFavoriteMapper;
    private final UserRatingMapper userRatingMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final PoiSearchService poiSearchService;

    @Value("${travel.cache.poi-detail-ttl-minutes:30}")
    private long detailTtlMinutes;

    @Value("${travel.cache.poi-null-ttl-seconds:60}")
    private long nullTtlSeconds;

    public PageData<PoiVO> search(PoiSearchQuery query) {
        normalizeSort(query);
        return poiSearchService.search(query);
    }

    /** 没有坐标时无法按距离排序，降级为评分排序，避免返回无意义结果 */
    private void normalizeSort(PoiSearchQuery query) {
        if (query.getSort() == null) {
            query.setSort("rating");
        }
        if ("distance".equals(query.getSort())
                && (query.getLng() == null || query.getLat() == null)) {
            query.setSort("rating");
        }
    }

    /**
     * POI 详情，Cache-Aside 模式：
     * 1) 命中空值占位直接返回 404，避免不存在的 id 反复打到数据库（缓存穿透）；
     * 2) 命中正常值先用主键查询校验上下架，再反序列化返回——管理端下架后不必等 TTL 过期；
     * 3) 未命中则查库，写缓存时 TTL 附加 0-300s 随机抖动，避免大量 key 同时过期（缓存雪崩）。
     * Redis 不可用时降级为直接查库，不阻断主流程。
     */
    public PoiDetailVO detail(Long id) {
        String cacheKey = DETAIL_KEY_PREFIX + id;
        String cached = readCache(cacheKey);
        if (NULL_PLACEHOLDER.equals(cached)) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        if (cached != null) {
            if (!isOnShelf(id)) {
                // 缓存里还是下架前的快照：立刻换成空值占位，后续请求直接 404
                writeCache(cacheKey, NULL_PLACEHOLDER, Duration.ofSeconds(nullTtlSeconds));
                throw new BizException(ErrorCode.POI_NOT_FOUND);
            }
            try {
                return objectMapper.readValue(cached, PoiDetailVO.class);
            } catch (Exception e) {
                log.warn("POI 详情缓存反序列化失败，回源查询：id={}, {}", id, e.getMessage());
            }
        }

        PoiDetailVO vo;
        try {
            vo = loadDetail(id);
        } catch (BizException e) {
            if (e.getErrorCode() == ErrorCode.POI_NOT_FOUND) {
                writeCache(cacheKey, NULL_PLACEHOLDER, Duration.ofSeconds(nullTtlSeconds));
            }
            throw e;
        }
        try {
            writeCache(cacheKey, objectMapper.writeValueAsString(vo),
                    Duration.ofMinutes(detailTtlMinutes)
                            .plusSeconds(ThreadLocalRandom.current().nextInt(300)));
        } catch (Exception e) {
            log.warn("POI 详情缓存写入失败：id={}, {}", id, e.getMessage());
        }
        return vo;
    }

    /** 主键查状态：命中缓存后仍要确认 POI 未下架，代价远小于回源 join 四张表 */
    private boolean isOnShelf(Long id) {
        Integer status = poiMapper.selectStatusById(id);
        return status != null && status == 1;
    }

    private PoiDetailVO loadDetail(Long id) {
        Poi poi = poiMapper.selectById(id);
        if (poi == null || poi.getStatus() == null || poi.getStatus() != 1) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }

        PoiDetailVO vo = new PoiDetailVO();
        vo.setPoi(poi);
        vo.setTags(poiTagMapper.selectList(
                        new LambdaQueryWrapper<PoiTag>()
                                .eq(PoiTag::getPoiId, id)
                                .orderByDesc(PoiTag::getWeight))
                // 同一标签可能来自多个来源，展示去重
                .stream().map(PoiTag::getTag).distinct().toList());
        List<PoiPhoto> photos = poiPhotoMapper.selectList(
                new LambdaQueryWrapper<PoiPhoto>()
                        .eq(PoiPhoto::getPoiId, id)
                        .orderByAsc(PoiPhoto::getSeq));
        // 高德图床返回 http，页面走 https 时会被浏览器按混合内容拦截，统一升为 https
        photos.forEach(photo -> photo.setUrl(toHttps(photo.getUrl())));
        vo.setPhotos(photos);
        vo.setHours(poiHoursMapper.selectList(
                new LambdaQueryWrapper<PoiHours>()
                        .eq(PoiHours::getPoiId, id)
                        .orderByAsc(PoiHours::getWeekday)));
        return vo;
    }

    private static String toHttps(String url) {
        if (url == null) {
            return null;
        }
        return url.startsWith("http://") ? "https://" + url.substring(7) : url;
    }

    /**
     * 当前登录用户对某个 POI 的个人状态。单独查询、不进详情缓存，
     * 避免把某个用户的收藏/评分写进公共缓存串给其他用户。
     */
    public PoiUserStateVO userState(Long poiId, Long userId) {
        Poi poi = poiMapper.selectById(poiId);
        if (poi == null || poi.getStatus() == null || poi.getStatus() != 1) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        PoiUserStateVO vo = new PoiUserStateVO();
        vo.setPoiId(poiId);
        Long favoriteCount = userFavoriteMapper.selectCount(
                new LambdaQueryWrapper<UserFavorite>()
                        .eq(UserFavorite::getUserId, userId)
                        .eq(UserFavorite::getPoiId, poiId));
        vo.setFavorited(favoriteCount != null && favoriteCount > 0);
        UserRating rating = userRatingMapper.selectOne(
                new LambdaQueryWrapper<UserRating>()
                        .eq(UserRating::getUserId, userId)
                        .eq(UserRating::getPoiId, poiId));
        vo.setMyScore(rating == null ? null : rating.getScore());
        return vo;
    }

    private String readCache(String key) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("Redis 读取失败，降级查库：{}", e.getMessage());
            return null;
        }
    }

    private void writeCache(String key, String value, Duration ttl) {
        try {
            redisTemplate.opsForValue().set(key, value, ttl);
        } catch (Exception e) {
            log.warn("Redis 写入失败，跳过缓存：{}", e.getMessage());
        }
    }

    public List<PoiVO> nearby(Long id, Integer radius, Integer limit) {
        Poi poi = poiMapper.selectById(id);
        if (poi == null) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        PoiSearchQuery query = new PoiSearchQuery();
        query.setLng(poi.getLng());
        query.setLat(poi.getLat());
        query.setRadius(radius == null ? 2000 : radius);
        query.setSort("distance");
        return poiSearchService.nearby(id, query, Math.min(limit == null ? 10 : limit, 30));
    }

    public List<Map<String, Object>> categories() {
        return poiMapper.categoryStats();
    }
}
