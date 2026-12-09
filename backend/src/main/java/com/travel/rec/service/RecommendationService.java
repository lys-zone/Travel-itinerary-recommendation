package com.travel.rec.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.behavior.entity.Interaction;
import com.travel.behavior.mapper.InteractionMapper;
import com.travel.mq.RecLogPublisher;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiVO;
import com.travel.poi.entity.PoiPhoto;
import com.travel.poi.mapper.PoiMapper;
import com.travel.poi.mapper.PoiPhotoMapper;
import com.travel.rec.client.RecAlgoClient;
import com.travel.rec.dto.AlgoRecallRequest;
import com.travel.rec.dto.AlgoRecallResponse;
import com.travel.rec.dto.RecHomeVO;
import com.travel.rec.dto.RecItemVO;
import com.travel.rec.entity.RecLog;
import com.travel.rec.mapper.RecLogMapper;
import com.travel.search.EsPoiSearchService;
import com.travel.search.EsQueryExecutor;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.user.entity.UserFavorite;
import com.travel.user.entity.UserInterest;
import com.travel.user.entity.UserProfile;
import com.travel.user.entity.UserRating;
import com.travel.user.mapper.UserFavoriteMapper;
import com.travel.user.mapper.UserInterestMapper;
import com.travel.user.mapper.UserProfileMapper;
import com.travel.user.mapper.UserRatingMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 首页推荐编排。
 * <p>
 * 职责边界：本服务负责装配用户画像与排除列表、调用算法服务、写 rec_log；
 * 召回与融合逻辑全部在 algo 侧，Java 不重复实现。
 * 算法服务不可用时降级为数据库高分查询，接口始终返回 200。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendationService {

    private static final int MAX_LIMIT = 30;
    private static final int MAX_EXCLUDE = 500;
    private static final int RECENT_DAYS = 30;
    private static final int MAX_DISTANCE_M = 20000;
    private static final int FALLBACK_RADIUS_M = 5000;
    private static final String COVER_KEY_PREFIX = "poi:cover:";
    /** 无图占位，避免无图 POI 每次都回查数据库 */
    private static final String NO_COVER = "NONE";
    private static final long COVER_TTL_MINUTES = 60;
    private static final long NO_COVER_TTL_SECONDS = 600;

    private final RecAlgoClient algoClient;
    private final UserInterestMapper userInterestMapper;
    private final UserProfileMapper userProfileMapper;
    private final UserFavoriteMapper userFavoriteMapper;
    private final UserRatingMapper userRatingMapper;
    private final InteractionMapper interactionMapper;
    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;
    private final PoiMapper poiMapper;
    private final PoiPhotoMapper poiPhotoMapper;
    private final EsPoiSearchService esPoiSearchService;
    private final EsQueryExecutor esQueryExecutor;
    private final RecLogMapper recLogMapper;
    private final RecLogPublisher recLogPublisher;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;

    /** 发现页每页住宿上限，0 表示排除住宿（住宿在发现页容易挤压景点与餐饮） */
    @Value("${travel.rec.home.max-stay:1}")
    private int homeMaxStay;

    /**
     * 探索温度：MMR 选择时给候选加 [0, temp] 的随机扰动。
     * 0 表示完全确定性（复现/评估用）；线上默认 0.08 只在小分差区间换人。
     */
    @Value("${travel.rec.home.explore-temp:0.08}")
    private double exploreTemp;

    /**
     * @param userId       未登录时为 null，按游客走城市热门；登录后按画像个性化
     * @param openNow      前端"现在出发"开关：只排除真实营业时段已关门的 POI
     * @param extraExclude 前端"换一批"已展示过的 POI，与用户历史排除合并后传给算法
     */
    public RecHomeVO home(Long userId, BigDecimal lng, BigDecimal lat, Integer limit,
                          boolean openNow, Double budgetAmount, List<Long> extraExclude,
                          String category) {
        int size = Math.min(limit == null ? 10 : limit, MAX_LIMIT);
        String categoryFilter = StringUtils.hasText(category) ? category.trim() : null;

        Map<String, Double> interests = new LinkedHashMap<>();
        AlgoRecallRequest.Profile profile =
                new AlgoRecallRequest.Profile("moderate", "medium", "solo", budgetAmount);
        Set<Long> excludeSet = new LinkedHashSet<>();
        if (extraExclude != null) {
            excludeSet.addAll(extraExclude);
        }
        if (userId != null) {
            interests = loadInterests(userId);
            UserProfile saved = userProfileMapper.selectById(userId);
            if (saved != null) {
                profile = new AlgoRecallRequest.Profile(
                        saved.getPace(), saved.getBudgetLevel(), saved.getCompanion(), budgetAmount);
            }
            excludeSet.addAll(loadExcludeIds(userId));
        }
        List<Long> excludeIds = excludeSet.stream().limit(MAX_EXCLUDE).toList();

        // 每次请求换一个探索种子：近似同分的候选有机会轮换，避免同一参数下首页永远同一批
        long seed = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        Optional<AlgoRecallResponse> called = algoClient.recall(new AlgoRecallRequest(
                userId, lng.doubleValue(), lat.doubleValue(), size,
                interests, profile, excludeIds, MAX_DISTANCE_M, openNow, homeMaxStay,
                seed, exploreTemp, categoryFilter));

        RecHomeVO vo = new RecHomeVO();
        if (called.isPresent()) {
            fillFromAlgo(vo, called.get());
        } else {
            fillFallback(vo, lng, lat, size, new LinkedHashSet<>(excludeIds), categoryFilter);
        }
        // 买过的景点不隐藏，但理由改为购买来源，提升可解释性
        if (userId != null && vo.getItems() != null && !vo.getItems().isEmpty()) {
            Set<Long> purchased = loadPurchasedPoiIds(userId);
            if (!purchased.isEmpty()) {
                vo.getItems().forEach(item -> {
                    if (purchased.contains(item.getId())) {
                        item.setReason("你购买过该景点");
                    }
                });
            }
        }
        saveLog(userId, vo);
        return vo;
    }

    private void fillFromAlgo(RecHomeVO vo, AlgoRecallResponse response) {
        Map<String, Object> stats = response.routeStats() == null ? Map.of() : response.routeStats();
        vo.setRequestId(response.requestId());
        vo.setModelVersion(response.modelVersion());
        vo.setLatencyMs(response.latencyMs() == null ? 0 : response.latencyMs());
        vo.setRouteStats(stats);
        vo.setFallback(Boolean.TRUE.equals(stats.get("fallback")));
        vo.setDegraded(false);
        List<RecItemVO> items = response.candidates() == null ? List.of()
                : response.candidates().stream().map(this::toItem).toList();
        fillCovers(items);
        vo.setItems(items);
    }

    /**
     * 封面图：先用 MGET 批量读缓存，只对未命中的 id 回查数据库并回填；
     * 无图 POI 写 {@link #NO_COVER} 短 TTL 占位，避免空值反复穿透。
     * Redis 异常时整体降级为直接查库，不影响推荐结果。
     */
    private void fillCovers(List<RecItemVO> items) {
        List<Long> ids = items.stream().map(RecItemVO::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, String> covers = loadCovers(ids);
        items.forEach(item -> item.setCoverUrl(covers.get(item.getId())));
    }

    private Map<Long, String> loadCovers(List<Long> ids) {
        try {
            return readCovers(ids);
        } catch (Exception e) {
            log.warn("封面缓存不可用，降级直接查库：{}", e.getMessage());
            return queryCovers(ids);
        }
    }

    private Map<Long, String> readCovers(List<Long> ids) {
        List<String> keys = ids.stream().map(id -> COVER_KEY_PREFIX + id).toList();
        List<String> cached = redisTemplate.opsForValue().multiGet(keys);
        Map<Long, String> covers = new HashMap<>();
        List<Long> missing = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String value = cached == null ? null : cached.get(i);
            if (value == null) {
                missing.add(ids.get(i));
            } else if (!NO_COVER.equals(value)) {
                covers.put(ids.get(i), value);
            }
        }
        if (missing.isEmpty()) {
            return covers;
        }

        Map<Long, String> fetched = queryCovers(missing);
        for (Long id : missing) {
            String url = fetched.get(id);
            if (url != null) {
                covers.put(id, url);
            }
            writeCover(id, url);
        }
        return covers;
    }

    private void writeCover(Long id, String url) {
        try {
            if (url == null) {
                redisTemplate.opsForValue().set(COVER_KEY_PREFIX + id, NO_COVER,
                        Duration.ofSeconds(NO_COVER_TTL_SECONDS));
            } else {
                redisTemplate.opsForValue().set(COVER_KEY_PREFIX + id, url,
                        Duration.ofMinutes(COVER_TTL_MINUTES)
                                .plusSeconds(ThreadLocalRandom.current().nextInt(600)));
            }
        } catch (Exception e) {
            log.warn("封面缓存写入失败，已忽略：{}", e.getMessage());
        }
    }

    private Map<Long, String> queryCovers(List<Long> ids) {
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, String> covers = new HashMap<>();
        poiPhotoMapper.selectList(new LambdaQueryWrapper<PoiPhoto>()
                        .in(PoiPhoto::getPoiId, ids)
                        .orderByAsc(PoiPhoto::getSeq))
                .forEach(photo -> covers.putIfAbsent(photo.getPoiId(), toHttps(photo.getUrl())));
        return covers;
    }

    private static String toHttps(String url) {
        if (url == null) {
            return null;
        }
        return url.startsWith("http://") ? "https://" + url.substring(7) : url;
    }

    /**
     * 算法服务不可用时的兜底：按评分取附近 POI，保证首页有内容可展示。
     * 严格说这不是个性化推荐，rec_log 里 model_version 记为 fallback-db 以便离线分析时剔除。
     */
    private void fillFallback(RecHomeVO vo, BigDecimal lng, BigDecimal lat, int size,
                              Set<Long> excludeIds, String category) {
        long start = System.currentTimeMillis();
        int limit = Math.min(size * 2, MAX_LIMIT * 2);
        PoiSearchQuery query = new PoiSearchQuery();
        query.setLng(lng);
        query.setLat(lat);
        query.setRadius(FALLBACK_RADIUS_M);
        query.setSort("rating");
        query.setCategory(category);
        // 与算法侧共用 poi.plannable：排除微设施与非旅游类目（TD-32）
        query.setPlannable(1);
        query.setPage(1);
        query.setSize(limit);

        AtomicReference<String> searchBackend = new AtomicReference<>("mysql");
        List<PoiVO> rows = esQueryExecutor.execute("推荐兜底",
                () -> {
                    searchBackend.set("es");
                    return esPoiSearchService.searchOnEs(query).getList();
                },
                () -> {
                    searchBackend.set("mysql");
                    return poiMapper.search(query, null, 0, limit);
                });
        // ES 索引可能短暂滞后；空结果时再给 MySQL 一次机会，避免首页空白
        if (rows.isEmpty() && "es".equals(searchBackend.get())) {
            searchBackend.set("mysql");
            rows = poiMapper.search(query, null, 0, limit);
        }
        List<RecItemVO> items = new ArrayList<>();
        int stayCount = 0;
        for (PoiVO row : rows) {
            if (excludeIds.contains(row.getId())) {
                continue;
            }
            if ("住宿服务".equals(row.getCategoryL1())) {
                if (homeMaxStay <= 0 || stayCount >= homeMaxStay) {
                    continue;
                }
                stayCount++;
            }
            RecItemVO item = new RecItemVO();
            item.setId(row.getId());
            item.setName(row.getName());
            item.setCategoryL1(row.getCategoryL1());
            item.setCategoryL2(row.getCategoryL2());
            item.setAdname(row.getAdname());
            item.setCoverUrl(row.getCoverUrl());
            item.setLng(row.getLng() == null ? null : row.getLng().doubleValue());
            item.setLat(row.getLat() == null ? null : row.getLat().doubleValue());
            item.setRating(row.getRating() == null ? null : row.getRating().doubleValue());
            item.setAvgCost(row.getAvgCost() == null ? null : row.getAvgCost().doubleValue());
            item.setDistance(row.getDistance() == null ? null : row.getDistance().intValue());
            item.setReason("附近高分推荐");
            items.add(item);
            if (items.size() >= size) {
                break;
            }
        }

        vo.setRequestId("rec_fallback_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        vo.setModelVersion("fallback-db");
        vo.setDegraded(true);
        vo.setFallback(false);
        vo.setLatencyMs((int) (System.currentTimeMillis() - start));
        vo.setRouteStats(Map.of(
                "reason", "algo service unavailable",
                "search_backend", searchBackend.get()));
        vo.setItems(items);
        log.info("推荐兜底完成：backend={}, items={}, latency={}ms",
                searchBackend.get(), items.size(), vo.getLatencyMs());
    }

    private RecItemVO toItem(AlgoRecallResponse.Candidate candidate) {
        RecItemVO item = new RecItemVO();
        item.setId(candidate.poiId());
        item.setName(candidate.name());
        item.setCategoryL1(candidate.categoryL1());
        item.setCategoryL2(candidate.categoryL2());
        item.setAdname(candidate.adname());
        item.setLng(candidate.lng());
        item.setLat(candidate.lat());
        item.setRating(candidate.rating());
        item.setAvgCost(candidate.avgCost());
        item.setCostEstimate(candidate.costEstimate());
        item.setStayMinutes(candidate.stayMinutes());
        item.setDistance(candidate.distanceM());
        item.setScore(candidate.score());
        item.setReason(candidate.reason());
        item.setRoutes(candidate.routes());
        item.setOpenNow(candidate.openNow());
        item.setHoursSource(candidate.hoursSource());
        return item;
    }

    private Map<String, Double> loadInterests(Long userId) {
        List<UserInterest> rows = userInterestMapper.selectList(
                new LambdaQueryWrapper<UserInterest>()
                        .eq(UserInterest::getUserId, userId)
                        .gt(UserInterest::getWeight, BigDecimal.ZERO));
        Map<String, Double> interests = new LinkedHashMap<>();
        for (UserInterest row : rows) {
            interests.put(row.getCategory(), row.getWeight().doubleValue());
        }
        return interests;
    }

    /** 已支付/履约/完成订单中的景点，用于推荐理由「你购买过该景点」 */
    private Set<Long> loadPurchasedPoiIds(Long userId) {
        List<Long> orderIds = orderInfoMapper.selectList(new LambdaQueryWrapper<OrderInfo>()
                        .eq(OrderInfo::getUserId, userId)
                        .in(OrderInfo::getStatus, List.of("PAID", "FULFILLING", "COMPLETED"))
                        .select(OrderInfo::getId)
                        .orderByDesc(OrderInfo::getId)
                        .last("LIMIT " + MAX_EXCLUDE))
                .stream()
                .map(OrderInfo::getId)
                .toList();
        if (orderIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> poiIds = new LinkedHashSet<>();
        orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, orderIds)
                        .isNotNull(OrderItem::getPoiId)
                        .select(OrderItem::getPoiId))
                .forEach(item -> poiIds.add(item.getPoiId()));
        return poiIds;
    }

    /**
     * 已看过的内容不再推：收藏、评分、近 30 天点击/收藏/加进行程。
     * 上限 500 条，避免重度用户把请求体撑大。
     */
    private List<Long> loadExcludeIds(Long userId) {
        Set<Long> ids = new LinkedHashSet<>();
        userFavoriteMapper.selectList(new LambdaQueryWrapper<UserFavorite>()
                        .eq(UserFavorite::getUserId, userId)
                        .select(UserFavorite::getPoiId))
                .forEach(row -> ids.add(row.getPoiId()));
        userRatingMapper.selectList(new LambdaQueryWrapper<UserRating>()
                        .eq(UserRating::getUserId, userId)
                        .select(UserRating::getPoiId))
                .forEach(row -> ids.add(row.getPoiId()));

        LocalDateTime since = LocalDateTime.now().minusDays(RECENT_DAYS);
        interactionMapper.selectList(new LambdaQueryWrapper<Interaction>()
                        .eq(Interaction::getUserId, userId)
                        .ge(Interaction::getTs, since)
                        .in(Interaction::getType, List.of("click", "favorite", "plan_add"))
                        .isNotNull(Interaction::getPoiId)
                        .select(Interaction::getPoiId)
                        .orderByDesc(Interaction::getTs)
                        .last("LIMIT " + MAX_EXCLUDE))
                .forEach(row -> ids.add(row.getPoiId()));

        return ids.stream().limit(MAX_EXCLUDE).toList();
    }

    /**
     * rec_log 是离线评估与效果看板的数据源。
     * 正常走 rec.log 队列异步落库；MQ 不可用时回落同步 insert，写日志失败不能影响推荐结果。
     */
    private void saveLog(Long userId, RecHomeVO vo) {
        try {
            RecLog recLog = new RecLog();
            recLog.setRequestId(vo.getRequestId());
            recLog.setUserId(userId);
            recLog.setScene("home");
            // 只记录离线分析需要的字段：coverUrl 等纯展示字段不入库，控制日志体积
            recLog.setCandidatesJson(objectMapper.writeValueAsString(
                    vo.getItems() == null ? List.of()
                            : vo.getItems().stream().map(RecommendationService::toLogItem).toList()));
            recLog.setChosenJson(objectMapper.writeValueAsString(
                    vo.getItems() == null ? List.of()
                            : vo.getItems().stream().map(RecItemVO::getId).toList()));
            recLog.setModelVersion(vo.getModelVersion());
            recLog.setContextJson(vo.getRouteStats() == null
                    ? null
                    : objectMapper.writeValueAsString(vo.getRouteStats()));
            if (!recLogPublisher.publish(recLog)) {
                recLogMapper.insert(recLog);
            }
        } catch (Exception e) {
            log.warn("推荐日志写入失败，已忽略：{}", e.getMessage());
        }
    }

    private static RecLogItem toLogItem(RecItemVO item) {
        return new RecLogItem(item.getId(), item.getName(), item.getCategoryL1(), item.getCategoryL2(),
                item.getRating(), item.getAvgCost(), item.getCostEstimate(), item.getStayMinutes(),
                item.getDistance(), item.getScore(), item.getReason(), item.getRoutes(),
                item.getOpenNow(), item.getHoursSource());
    }

    /** rec_log 落库用的紧凑结构：保留打分与各路召回信号，去掉封面、坐标等纯展示字段 */
    private record RecLogItem(Long id, String name, String categoryL1, String categoryL2,
                              Double rating, Double avgCost, Double costEstimate, Integer stayMinutes,
                              Integer distance, Double score, String reason,
                              Map<String, Double> routes, Boolean openNow, String hoursSource) {
    }
}
