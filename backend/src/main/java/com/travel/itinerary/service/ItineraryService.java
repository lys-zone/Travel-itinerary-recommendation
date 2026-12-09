package com.travel.itinerary.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.itinerary.client.ItineraryAlgoClient;
import com.travel.itinerary.dto.AlgoLegsRequest;
import com.travel.itinerary.dto.AlgoLegsResponse;
import com.travel.itinerary.dto.AddItemRequest;
import com.travel.itinerary.dto.AlgoPlanRequest;
import com.travel.itinerary.dto.AlgoPlanResponse;
import com.travel.itinerary.dto.DayRelaxResult;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryGuideVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.dto.ItineraryListItemVO;
import com.travel.itinerary.dto.ItineraryPlanRequest;
import com.travel.itinerary.dto.ItineraryRelatedProductsVO;
import com.travel.itinerary.dto.ItineraryVO;
import com.travel.itinerary.dto.LockItemRequest;
import com.travel.itinerary.dto.OrderDayRequest;
import com.travel.itinerary.dto.PlanDay;
import com.travel.itinerary.dto.PlanItem;
import com.travel.itinerary.dto.PlanParamsSnapshot;
import com.travel.itinerary.dto.PlanPreview;
import com.travel.itinerary.dto.PlanSummary;
import com.travel.itinerary.dto.RenameItineraryRequest;
import com.travel.itinerary.dto.ReplaceItemRequest;
import com.travel.itinerary.dto.ItineraryUndoSnapshot;
import com.travel.itinerary.dto.ItineraryUndoHistoryVO;
import com.travel.itinerary.dto.SavePreviewRequest;
import com.travel.itinerary.dto.ShareMetaVO;
import com.travel.itinerary.dto.ShareVO;
import com.travel.itinerary.dto.SharedItineraryVO;
import com.travel.itinerary.dto.UpdateStayRequest;
import com.travel.itinerary.entity.Itinerary;
import com.travel.itinerary.entity.ItineraryItem;
import com.travel.itinerary.mapper.ItineraryItemMapper;
import com.travel.itinerary.mapper.ItineraryMapper;
import com.travel.poi.entity.Poi;
import com.travel.poi.entity.PoiPhoto;
import com.travel.poi.mapper.PoiMapper;
import com.travel.poi.mapper.PoiPhotoMapper;
import com.travel.trade.fulfillment.entity.UserEntitlement;
import com.travel.trade.fulfillment.mapper.UserEntitlementMapper;
import com.travel.trade.product.service.ProductService;
import com.travel.user.entity.UserInterest;
import com.travel.user.entity.UserProfile;
import com.travel.user.mapper.UserInterestMapper;
import com.travel.user.mapper.UserProfileMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 行程生成编排。
 * <p>
 * 职责边界：本服务负责装配画像（含 TD-33 的本次请求临时覆盖）、调用算法服务、
 * 落库 itinerary / itinerary_item；规划逻辑全部在 algo 侧，Java 不重复实现。
 * <p>
 * 算法调用放在事务之外（ALNS 单次 2~5 秒），拿到结果后再开启短事务写入两张表。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItineraryService {

    private static final String CITY_ADCODE = "330100";
    private static final double CITY_CENTER_LNG = 120.1536;
    private static final double CITY_CENTER_LAT = 30.2875;
    private static final String PLAN_LOCK_PREFIX = "itinerary:plan:lock:";
    private static final String PREVIEW_PREFIX = "itinerary:preview:";
    private static final String UNDO_PREFIX = "itinerary:undo:v2:";
    /** 多步撤销最多保留的步数 */
    private static final int UNDO_MAX_STEPS = 8;
    /** 手动编辑的单步撤销有效期 */
    private static final Duration UNDO_TTL = Duration.ofMinutes(10);
    private static final String UNDO_DAY = "DAY";
    private static final String UNDO_STRUCTURE = "STRUCTURE";
    private static final String UNDO_MOVE = "MOVE";
    /** 多动作合并快照：内部 steps 按执行顺序保存，撤销时逆序恢复 */
    private static final String UNDO_COMPOSITE = "COMPOSITE";
    /** 与生成接口保持一致的单行程天数上限 */
    private static final int MAX_DAYS = 15;
    /** 手动可切换的交通方式 */
    private static final Set<String> TRAVEL_MODES =
            Set.of("walk", "cycling", "driving", "transit", "self_drive");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final String ITEM_LODGING = "lodging";
    private static final String ITEM_MEAL = "meal";
    private static final String CATEGORY_FOOD = "餐饮服务";
    private static final String CATEGORY_SIGHT = "风景名胜";
    private static final String GUIDE_ENTITLEMENT_CODE = "ITINERARY_GUIDE";
    private static final Set<String> PREFERRED_TAGS = Set.of("自然风光", "名山丘陵", "名山大川", "湖泊河流",
            "湿地公园", "森林公园", "森林草原");
    /** 当前线程的撤销批量收集器；助手多动作执行期间把各步快照合并成一步 */
    private static final ThreadLocal<UndoBatch> UNDO_BATCH = new ThreadLocal<>();
    /** 撤销标签里用到的 POI 名称缓存（最多 512 条，LRU） */
    private final Map<Long, String> poiNameCache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, String> eldest) {
                    return size() > 512;
                }
            });

    /** 一次批量编辑的撤销收集器；label 作为合并后撤销步的描述 */
    private static final class UndoBatch {
        private String label;
        private String batchId;
        private final List<String> snapshots = new ArrayList<>();

        private UndoBatch(String label, String batchId) {
            this.label = label;
            this.batchId = batchId;
        }
    }

    private final ItineraryAlgoClient algoClient;
    private final ItineraryMapper itineraryMapper;
    private final ItineraryItemMapper itineraryItemMapper;
    private final PoiMapper poiMapper;
    private final PoiPhotoMapper poiPhotoMapper;
    private final UserEntitlementMapper userEntitlementMapper;
    private final ProductService productService;
    private final UserProfileMapper userProfileMapper;
    private final UserInterestMapper userInterestMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final StringRedisTemplate redisTemplate;

    @Value("${travel.plan.lock-ttl-seconds:60}")
    private int lockTtlSeconds;

    @Value("${travel.plan.max-concurrent:2}")
    private int maxConcurrent;

    @Value("${travel.plan.preview-ttl-minutes:30}")
    private int previewTtlMinutes;

    @Value("${travel.share.base-url:http://localhost:5173/share}")
    private String shareBaseUrl;

    @Value("${travel.share.ttl-days:7}")
    private int shareTtlDays;

    /** 同时进行的行程生成上限（单实例；多实例需换成分布式限流） */
    private Semaphore planSlots;

    @PostConstruct
    void initPlanSlots() {
        this.planSlots = new Semaphore(Math.max(1, maxConcurrent), true);
    }

    public ItineraryVO plan(Long userId, ItineraryPlanRequest req) {
        int days = req.getDays();
        // 晚数默认 days-1；显式传入时不晚于天数（支持「3 天 4 夜」以外的正常组合）
        int nights = req.getNights() != null ? Math.min(req.getNights(), days) : Math.max(0, days - 1);

        // TD-33：请求临时覆盖 > 画像快照 > 默认值，全程不回写 user_profile
        UserProfile profile = userProfileMapper.selectById(userId);
        String pace = firstNonBlank(req.getPace(), profile == null ? null : profile.getPace(), "moderate");
        String budgetLevel = firstNonBlank(req.getBudgetLevel(),
                profile == null ? null : profile.getBudgetLevel(), "medium");
        String companion = firstNonBlank(req.getCompanion(),
                profile == null ? null : profile.getCompanion(), "solo");
        Map<String, Double> interests = resolveInterests(userId, req.getInterests());
        List<String> preferredTags = req.getPreferredTags() == null ? List.of() : req.getPreferredTags().stream()
                .filter(PREFERRED_TAGS::contains).distinct().toList();
        List<String> avoidTags = req.getAvoidTags() == null ? List.of() : req.getAvoidTags().stream()
                .filter(PREFERRED_TAGS::contains).distinct().toList();
        boolean strictTagFilter = Boolean.TRUE.equals(req.getStrictTagFilter());

        List<Long> mustVisitIds = req.getMustVisitIds() == null ? List.of() : req.getMustVisitIds();
        if (mustVisitIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "必去点 ID 必须为正整数");
        }
        List<List<Long>> mustVisitByDay = normalizeMustVisitByDay(req.getMustVisitByDay(), days);
        if (req.getLodgingPoiId() != null && req.getLodgingPoiId() <= 0) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指定酒店 ID 必须为正整数");
        }
        List<Long> lodgingPoiIds = normalizeLodgingIds(
                req.getLodgingPoiIds(), req.getLodgingPoiId(), nights);

        double lng = req.getStartLng() == null ? CITY_CENTER_LNG : req.getStartLng().doubleValue();
        double lat = req.getStartLat() == null ? CITY_CENTER_LAT : req.getStartLat().doubleValue();
        LocalDate startDate = req.getStartDate() == null ? LocalDate.now() : req.getStartDate();
        String lodgingPreference = firstNonBlank(req.getLodgingPreference(), null, "auto");
        boolean useAlns = !Boolean.FALSE.equals(req.getUseAlns());
        String title = StringUtils.hasText(req.getTitle())
                ? req.getTitle().trim() : "杭州" + days + "日游";
        boolean preview = Boolean.TRUE.equals(req.getPreview());

        // TD-51：相同参数在生成中的并发互斥；每次生成都会重新计算，不复用旧行程
        // 标题只是展示字段，不参与指纹：改标题不影响并发判定
        String hash = fingerprint(userId, days, nights, pace, budgetLevel,
                req.getBudgetAmount(), req.getDailyBudget(), interests, companion,
                startDate, lng, lat, lodgingPreference, mustVisitIds,
                mustVisitByDay, lodgingPoiIds, useAlns, preferredTags, avoidTags, strictTagFilter);
        if (!planSlots.tryAcquire()) {
            throw new BizException(ErrorCode.RATE_LIMITED, "行程生成繁忙，请稍后重试");
        }
        String lockKey = PLAN_LOCK_PREFIX + userId + ":" + hash;
        try {
            if (!acquirePlanLock(lockKey)) {
                throw new BizException(ErrorCode.DUPLICATE_DATA, "相同行程正在生成中，请勿重复提交");
            }
            try {
                AlgoPlanRequest algoRequest = new AlgoPlanRequest(
                        userId, lng, lat, days, nights, pace, budgetLevel,
                        doubleOrNull(req.getBudgetAmount()), doubleOrNull(req.getDailyBudget()),
                        interests, companion, preferredTags, avoidTags, strictTagFilter, startDate.toString(),
                        lodgingPreference, mustVisitIds, mustVisitByDay, lodgingPoiIds,
                        req.getLodgingPoiId(), useAlns);

                AlgoPlanResponse response = algoClient.plan(algoRequest)
                        .orElseThrow(() -> new BizException(ErrorCode.ITINERARY_ALGO_UNAVAILABLE));

                List<PlanDay> planDays = response.days() == null ? List.of() : response.days();
                PlanSummary summary = response.summary();
                if (planDays.isEmpty()) {
                    String reason = summary == null || !StringUtils.hasText(summary.getReason())
                            ? ErrorCode.ITINERARY_GENERATE_FAILED.getMessage() : summary.getReason();
                    throw new BizException(ErrorCode.ITINERARY_GENERATE_FAILED, reason);
                }
                boolean feasible = summary != null && Boolean.TRUE.equals(summary.getFeasible());

                Itinerary entity = new Itinerary();
                entity.setUserId(userId);
                entity.setCityAdcode(CITY_ADCODE);
                entity.setTitle(title);
                entity.setStartDate(startDate);
                entity.setDays(days);
                entity.setNights(nights);
                entity.setPace(pace);
                entity.setBudgetLevel(budgetLevel);
                entity.setBudgetAmount(req.getBudgetAmount());
                entity.setCompanion(companion);
                entity.setInterests(toJson(new ArrayList<>(interests.keySet())));
                entity.setParamsJson(response.params() == null ? null : toJson(response.params()));
                entity.setTotalCost(summary.getTotalCost() == null
                        ? null : BigDecimal.valueOf(summary.getTotalCost())
                        .setScale(2, RoundingMode.HALF_UP));
                entity.setTotalTravelMinutes(summary.getTotalTravelMinutes());
                entity.setTotalDistanceM(summary.getTotalDistanceM());
                // 有未满足硬约束（预算超支 / 必去点排不下）时存为 draft，便于前端提示用户调整
                entity.setStatus(feasible ? "generated" : "draft");
                entity.setAlgoVersion(response.modelVersion());
                entity.setRequestHash(hash);

                if (preview) {
                    return previewVO(userId, entity, planDays, response);
                }
                Long itineraryId = transactionTemplate.execute(status -> persist(entity, planDays));
                return buildVO(itineraryId, entity, response);
            } finally {
                releasePlanLock(lockKey);
            }
        } finally {
            planSlots.release();
        }
    }

    /** 预览：结果暂存 Redis，返回 previewId；确认保存前不写库，避免同参数堆多条记录。 */
    private ItineraryVO previewVO(Long userId, Itinerary entity, List<PlanDay> days,
                                  AlgoPlanResponse response) {
        String previewId = UUID.randomUUID().toString().replace("-", "");
        PlanPreview snapshot = new PlanPreview();
        snapshot.setUserId(userId);
        snapshot.setItinerary(entity);
        snapshot.setDays(days);
        snapshot.setResponse(response);
        try {
            redisTemplate.opsForValue().set(PREVIEW_PREFIX + userId + ":" + previewId,
                    objectMapper.writeValueAsString(snapshot),
                    Duration.ofMinutes(Math.max(1, previewTtlMinutes)));
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("行程预览缓存写入失败：{}", e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "预览暂存失败，请重新生成");
        }

        ItineraryVO vo = new ItineraryVO();
        vo.setPreviewId(previewId);
        vo.setTitle(entity.getTitle());
        vo.setAlgoVersion(response.modelVersion());
        vo.setRequestId(response.requestId());
        vo.setLatencyMs(response.latencyMs() == null ? 0 : response.latencyMs());
        vo.setReused(false);
        vo.setSummary(response.summary());
        vo.setDays(days);
        vo.setParams(response.params());
        vo.setAlns(response.alns());
        return vo;
    }

    /**
     * 保存预览：从缓存取出结果落库。
     * 先删除缓存再写库，保证同一预览被双击时只有第一个请求能保存。
     */
    public ItineraryVO savePreview(Long userId, SavePreviewRequest request) {
        String key = PREVIEW_PREFIX + userId + ":" + request.getPreviewId();
        String json;
        try {
            json = redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("行程预览缓存读取失败：{}", e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "预览缓存暂不可用，请重新生成");
        }
        if (!StringUtils.hasText(json)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        PlanPreview snapshot;
        try {
            snapshot = objectMapper.readValue(json, PlanPreview.class);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        if (snapshot == null || snapshot.getItinerary() == null
                || !Objects.equals(snapshot.getUserId(), userId)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        try {
            Boolean removed = redisTemplate.delete(key);
            if (!Boolean.TRUE.equals(removed)) {
                throw new BizException(ErrorCode.DUPLICATE_DATA, "该预览已保存或已过期");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("行程预览缓存删除失败（继续保存）：{}", e.getMessage());
        }

        Itinerary entity = snapshot.getItinerary();
        if (StringUtils.hasText(request.getTitle())) {
            entity.setTitle(request.getTitle().trim());
        }
        List<PlanDay> days = snapshot.getDays() == null ? List.of() : snapshot.getDays();
        if (days.isEmpty() || snapshot.getResponse() == null) {
            throw new BizException(ErrorCode.ITINERARY_GENERATE_FAILED, "预览结果为空，请重新生成");
        }
        Long id = transactionTemplate.execute(status -> persist(entity, days));
        return buildVO(id, entity, snapshot.getResponse());
    }

    /**
     * 预览讲解：读取本人预览快照并转成详情结构，不落库、不消费缓存。
     * 讲解只依赖行程数据与参数快照，与保存后的口径一致。
     */
    public ItineraryDetailVO previewDetail(Long userId, String previewId) {
        String key = PREVIEW_PREFIX + userId + ":" + previewId;
        String json;
        try {
            json = redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("行程预览缓存读取失败：{}", e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "预览缓存暂不可用，请重新生成");
        }
        if (!StringUtils.hasText(json)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        PlanPreview snapshot;
        try {
            snapshot = objectMapper.readValue(json, PlanPreview.class);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        if (snapshot == null || snapshot.getItinerary() == null
                || !Objects.equals(snapshot.getUserId(), userId)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "预览已过期，请重新生成");
        }
        Itinerary entity = snapshot.getItinerary();
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setTitle(entity.getTitle());
        detail.setStartDate(entity.getStartDate());
        detail.setDayCount(entity.getDays());
        detail.setNights(entity.getNights());
        detail.setPace(entity.getPace());
        detail.setBudgetLevel(entity.getBudgetLevel());
        detail.setBudgetAmount(entity.getBudgetAmount());
        detail.setCompanion(entity.getCompanion());
        detail.setTotalCost(entity.getTotalCost());
        detail.setTotalTravelMinutes(entity.getTotalTravelMinutes());
        detail.setTotalDistanceM(entity.getTotalDistanceM());
        List<PlanDay> days = snapshot.getDays() == null ? List.of() : snapshot.getDays();
        detail.setDays(days.stream().map(this::toPreviewDay).toList());
        if (snapshot.getResponse() != null && snapshot.getResponse().params() != null) {
            PlanParamsSnapshot params = snapshot.getResponse().params();
            Map<String, Object> snapshotParams = new LinkedHashMap<>();
            snapshotParams.put("lodgingPoiIds", params.getLodgingPoiIds());
            snapshotParams.put("budgetAmount", params.getBudgetAmount());
            snapshotParams.put("dailyBudget", params.getDailyBudget());
            detail.setParams(snapshotParams);
        }
        return detail;
    }

    private ItineraryDayVO toPreviewDay(PlanDay day) {
        ItineraryDayVO vo = new ItineraryDayVO();
        vo.setDayIndex(day.getDayIndex());
        vo.setDate(parsePreviewDate(day.getDate()));
        vo.setTravelMinutes(day.getTravelMinutes());
        vo.setDistanceM(day.getDistanceM());
        vo.setCost(day.getCost() == null ? null : BigDecimal.valueOf(day.getCost()));
        List<PlanItem> sourceItems = day.getItems() == null ? List.of() : day.getItems();
        vo.setItems(sourceItems.stream().map(this::toPreviewItem).toList());
        return vo;
    }

    private ItineraryItemVO toPreviewItem(PlanItem item) {
        ItineraryItemVO vo = new ItineraryItemVO();
        vo.setSeq(item.getSeq());
        vo.setPoiId(item.getPoiId());
        vo.setPoiName(item.getName());
        vo.setCategoryL1(item.getCategoryL1());
        vo.setCategoryL2(item.getCategoryL2());
        vo.setItemType(item.getItemType());
        vo.setFromPoiId(item.getFromPoiId());
        vo.setArriveTime(parsePreviewTime(item.getArriveTime()));
        vo.setLeaveTime(parsePreviewTime(item.getLeaveTime()));
        vo.setStayMinutes(item.getStayMinutes());
        vo.setTravelMinutes(item.getTravelMinutes());
        vo.setTravelDistanceM(item.getTravelDistanceM());
        vo.setTravelCost(item.getTravelCost() == null ? null : BigDecimal.valueOf(item.getTravelCost()));
        vo.setCostEstimate(item.getCostEstimate() == null ? null : BigDecimal.valueOf(item.getCostEstimate()));
        vo.setTravelMode(item.getTravelMode());
        vo.setMustVisit(item.getMustVisit());
        return vo;
    }

    private static LocalDate parsePreviewDate(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static LocalTime parsePreviewTime(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return LocalTime.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 重命名：只改标题，不重算也不改变指纹。 */
    public void rename(Long userId, Long id, RenameItineraryRequest request) {
        requireOwned(userId, id);
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, id)
                .set(Itinerary::getTitle, request.getTitle().trim()));
    }

    /**
     * 替换单个条目：用新 POI 替换当前站点，保留原停留时长，重算当天交通与时刻，
     * 并汇总主表花费/交通/距离。住宿条目不允许替换。
     */
    public ItineraryDetailVO replaceItem(Long userId, Long itineraryId, Long itemId,
                                         ReplaceItemRequest request) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem target = requireItem(itineraryId, itemId);
        boolean targetLodging = ITEM_LODGING.equals(target.getItemType());
        Poi poi = poiMapper.selectById(request.getPoiId());
        if (poi == null || poi.getStatus() == null || poi.getStatus() != 1) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        boolean poiLodging = "住宿服务".equals(poi.getCategoryL1());
        if (targetLodging != poiLodging) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    targetLodging ? "酒店只能替换为住宿类地点" : "景点/餐饮不能替换为住宿");
        }
        if (Objects.equals(poi.getId(), target.getPoiId())) {
            return detail(userId, itineraryId);
        }
        List<ItineraryItem> before = dayItems(itineraryId, target.getDayIndex());
        String undoJson = undoSnapshot(target.getDayIndex(), itinerary, before,
                String.format("把第 %d 天的点位替换为「%s」", target.getDayIndex(), poi.getName()));
        transactionTemplate.executeWithoutResult(status -> {
            // 原站点是必去点时，从参数快照中移除，避免重规划仍要求旧 POI
            if (target.getLocked() != null && target.getLocked() == 1) {
                syncMustVisit(itineraryId, itinerary.getParamsJson(), target.getPoiId(), false);
            }
            ItineraryItem patch = new ItineraryItem();
            patch.setId(target.getId());
            patch.setPoiId(poi.getId());
            if (targetLodging) {
                // 换酒店：保留入住时间与晚数，只更新酒店与价格
                patch.setItemType(ITEM_LODGING);
                patch.setCostEstimate(poi.getAvgCost() != null
                        ? poi.getAvgCost().setScale(2, RoundingMode.HALF_UP)
                        : nvlDecimal(target.getCostEstimate()));
            } else {
                boolean food = CATEGORY_FOOD.equals(poi.getCategoryL1());
                patch.setItemType(food ? ITEM_MEAL : "visit");
                patch.setCostEstimate(replacementCost(poi, target.getCostEstimate()));
                // 替换后的站点不再是用户指定的必去点，避免误解锁规则
                patch.setLocked(0);
            }
            itineraryItemMapper.updateById(patch);
            if (targetLodging) {
                recalcLodgingLeg(target.getId(), poi);
            }

            if (!targetLodging) {
                List<ItineraryItem> dayItems = itineraryItemMapper.selectList(
                        new LambdaQueryWrapper<ItineraryItem>()
                                .eq(ItineraryItem::getItineraryId, itineraryId)
                                .eq(ItineraryItem::getDayIndex, target.getDayIndex())
                                .orderByAsc(ItineraryItem::getSeq));
                if (!dayItems.isEmpty()) {
                    recalcDay(dayItems, firstFromPoiId(dayItems), plannedDayStart(itinerary));
                }
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 设置/取消必去点：同步条目 locked 与参数快照 mustVisitIds，重新规划时仍带上。 */
    public ItineraryDetailVO lockItem(Long userId, Long itineraryId, Long itemId,
                                      LockItemRequest request) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (ITEM_LODGING.equals(item.getItemType())) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "住宿条目不支持设为必去点，可以调整入住时间或换酒店");
        }
        boolean locked = Boolean.TRUE.equals(request.getLocked());
        // 幂等：已是目标状态时直接返回，不重复写撤销快照
        if (Integer.valueOf(1).equals(item.getLocked()) == locked) {
            return detail(userId, itineraryId);
        }
        List<ItineraryItem> before = dayItems(itineraryId, item.getDayIndex());
        String undoJson = undoSnapshot(item.getDayIndex(), itinerary, before,
                String.format("第 %d 天%s", item.getDayIndex(), locked ? "设为必去" : "取消必去"));
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getLocked, locked ? 1 : 0));
            syncMustVisit(itinerary.getId(), itinerary.getParamsJson(), item.getPoiId(), locked);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 手动添加点位：默认插到当天住宿之前，停留与消费按类别取默认值。 */
    public ItineraryDetailVO addItem(Long userId, Long itineraryId, AddItemRequest request) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        Integer dayIndex = request.getDayIndex();
        if (dayIndex == null || dayIndex < 1 || dayIndex > itinerary.getDays()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        Poi poi = poiMapper.selectById(request.getPoiId());
        if (poi == null || poi.getStatus() == null || poi.getStatus() != 1) {
            throw new BizException(ErrorCode.POI_NOT_FOUND);
        }
        boolean food = CATEGORY_FOOD.equals(poi.getCategoryL1());
        List<ItineraryItem> dayItems = dayItems(itineraryId, dayIndex);
        if (dayItems.stream().anyMatch(item -> Objects.equals(item.getPoiId(), poi.getId()))) {
            throw new BizException(ErrorCode.INVALID_PARAM, "该点位已在当天行程中");
        }
        String undoJson = undoSnapshot(dayIndex, itinerary, dayItems,
                String.format("添加「%s」到第 %d 天", poi.getName(), dayIndex));
        transactionTemplate.executeWithoutResult(status -> {
            ItineraryItem item = new ItineraryItem();
            item.setItineraryId(itineraryId);
            item.setDayIndex(dayIndex);
            // 先占一个临时序号，统一重排后再写最终值，避开 day+seq 唯一键
            item.setSeq(0);
            item.setPoiId(poi.getId());
            item.setItemType(food ? ITEM_MEAL : "visit");
            item.setFromPoiId(0L);
            item.setStayMinutes(food ? 60 : 90);
            item.setTravelMinutes(0);
            item.setTravelDistanceM(0);
            item.setTravelCost(BigDecimal.ZERO);
            item.setCostEstimate(replacementCost(poi, null));
            item.setTravelMode("estimate");
            item.setLocked(0);
            itineraryItemMapper.insert(item);

            List<ItineraryItem> ordered = new ArrayList<>();
            for (ItineraryItem existing : dayItems) {
                if (!ITEM_LODGING.equals(existing.getItemType())) ordered.add(existing);
            }
            int insertAt = ordered.size();
            if (request.getAfterItemId() != null) {
                for (int i = 0; i < ordered.size(); i++) {
                    if (Objects.equals(ordered.get(i).getId(), request.getAfterItemId())) {
                        insertAt = i + 1;
                        break;
                    }
                }
            }
            ordered.add(insertAt, item);
            for (ItineraryItem existing : dayItems) {
                if (ITEM_LODGING.equals(existing.getItemType())) ordered.add(existing);
            }
            Long startPoiId = firstFromPoiId(dayItems);
            resequenceDay(itineraryId, dayIndex, ordered);
            recalcDay(ordered, startPoiId, plannedDayStart(itinerary));
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /**
     * 在末尾追加一天。原最后一天变成中间天，可按需补一晚住宿（复制原最后一晚酒店），
     * 已有条目、排序与必去不变；新天从空白开始。
     */
    public ItineraryDetailVO addDay(Long userId, Long itineraryId, boolean withLodging,
                                    Integer afterDayIndex, Long lodgingPoiId) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        int oldDays = itinerary.getDays() == null ? 0 : itinerary.getDays();
        if (oldDays >= MAX_DAYS) {
            throw new BizException(ErrorCode.INVALID_PARAM, "行程最多支持 " + MAX_DAYS + " 天");
        }
        Poi selectedLodging = null;
        if (lodgingPoiId != null) {
            selectedLodging = poiMapper.selectById(lodgingPoiId);
            if (selectedLodging == null || selectedLodging.getStatus() == null
                    || selectedLodging.getStatus() != 1
                    || !"住宿服务".equals(selectedLodging.getCategoryL1())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "指定的酒店无效");
            }
        }
        int insertAfter = afterDayIndex == null || afterDayIndex >= oldDays ? oldDays : afterDayIndex;
        if (insertAfter < 1) {
            throw new BizException(ErrorCode.INVALID_PARAM, "插入位置超出行程范围");
        }
        boolean atEnd = insertAfter >= oldDays;
        int newDays = oldDays + 1;
        int newDayIndex = insertAfter + 1;
        int oldNights = itinerary.getNights() == null ? Math.max(0, oldDays - 1) : itinerary.getNights();
        // 常规「N 天 N-1 晚」或明确指定酒店时才加一晚；自定义夜数与无来源保持原夜数
        boolean standardNights = oldNights == Math.max(0, oldDays - 1);
        ItineraryItem lodgingSource = null;
        if (withLodging && (standardNights || selectedLodging != null)) {
            lodgingSource = atEnd ? lastLodging(itineraryId, oldDays) : dayLodging(itineraryId, insertAfter);
        }
        boolean addLodging = withLodging && (selectedLodging != null || lodgingSource != null);
        int newNights = addLodging ? oldNights + 1 : oldNights;
        String paramsBefore = itinerary.getParamsJson();
        List<Long> copiedIds = new ArrayList<>();
        ItineraryItem source = lodgingSource;
        Poi chosenHotel = selectedLodging;
        transactionTemplate.executeWithoutResult(status -> {
            if (!atEnd) {
                // 倒序后移整天空天，避开 (itinerary_id, day_index, seq) 唯一键
                for (int day = oldDays; day >= insertAfter + 1; day--) {
                    itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                            .eq(ItineraryItem::getItineraryId, itineraryId)
                            .eq(ItineraryItem::getDayIndex, day)
                            .set(ItineraryItem::getDayIndex, day + 1));
                }
            }
            itinerary.setDays(newDays);
            itinerary.setNights(newNights);
            syncParamsDays(itinerary, newDays, newNights);
            itineraryMapper.updateById(itinerary);
            if (addLodging) {
                // 末尾追加补到原最后一天；中间插入补到新插入的那一天
                int targetDay = atEnd ? oldDays : newDayIndex;
                List<ItineraryItem> targetItems = dayItems(itineraryId, targetDay);
                ItineraryItem copy = new ItineraryItem();
                copy.setItineraryId(itineraryId);
                copy.setDayIndex(targetDay);
                copy.setSeq(targetItems.size() + 1);
                copy.setPoiId(chosenHotel != null ? chosenHotel.getId()
                        : source == null ? null : source.getPoiId());
                copy.setItemType(ITEM_LODGING);
                copy.setFromPoiId(source == null ? 0L : source.getFromPoiId());
                LocalTime arrive;
                if (atEnd) {
                    arrive = lastLeaveTime(targetItems,
                            source == null ? LocalTime.of(18, 0) : source.getArriveTime());
                } else {
                    arrive = source == null ? lastLeaveTime(targetItems, LocalTime.of(18, 0))
                            : source.getArriveTime();
                }
                copy.setArriveTime(arrive);
                copy.setLeaveTime(arrive);
                copy.setStayMinutes(0);
                copy.setTravelMinutes(source == null ? 0 : source.getTravelMinutes());
                copy.setTravelDistanceM(source == null ? 0 : source.getTravelDistanceM());
                copy.setTravelCost(source == null ? BigDecimal.ZERO : source.getTravelCost());
                BigDecimal hotelCost = chosenHotel != null && chosenHotel.getAvgCost() != null
                        ? chosenHotel.getAvgCost().setScale(2, RoundingMode.HALF_UP)
                        : source == null ? BigDecimal.ZERO : source.getCostEstimate();
                copy.setCostEstimate(hotelCost);
                copy.setTravelMode(source == null ? "estimate" : source.getTravelMode());
                copy.setLocked(0);
                itineraryItemMapper.insert(copy);
                copiedIds.add(copy.getId());
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId,
                structureSnapshot(oldDays, oldNights, paramsBefore, copiedIds, List.of(), newDayIndex, null,
                        String.format("添加第 %d 天", newDayIndex)));
        return detail(userId, itineraryId);
    }

    /**
     * 删除任意一天：默认只允许删除空白天；force=true 时连同当天全部点位一起删除。
     * 删除中间天时后续天整体前移；夜数超过「新天数-1」时同步回退。
     */
    public ItineraryDetailVO removeDay(Long userId, Long itineraryId, Integer dayIndex, boolean force) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        int days = itinerary.getDays() == null ? 0 : itinerary.getDays();
        if (dayIndex == null || dayIndex < 1 || dayIndex > days) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        if (days <= 1) {
            throw new BizException(ErrorCode.INVALID_PARAM, "行程至少保留 1 天");
        }
        List<ItineraryItem> targetItems = dayItems(itineraryId, dayIndex);
        List<ItineraryItem> targetLodging = targetItems.stream()
                .filter(item -> ITEM_LODGING.equals(item.getItemType()))
                .toList();
        int contentCount = targetItems.size() - targetLodging.size();
        if (contentCount > 0 && !force) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    String.format("第 %d 天还有 %d 个点位，请先清空后再删除", dayIndex, contentCount));
        }
        int newDays = days - 1;
        int oldNights = itinerary.getNights() == null ? Math.max(0, days - 1) : itinerary.getNights();
        // 目标天只有住宿时，这一晚会随天一起删除
        int newNights = Math.max(0, oldNights - (targetLodging.isEmpty() ? 0 : 1));
        List<ItineraryItem> removed = new ArrayList<>(force ? targetItems : targetLodging);
        if (newNights > Math.max(0, newDays - 1)) {
            // 删除后新最后一天不应再有住宿，压缩后对应原行程的最后一天
            int surplusDay = dayIndex <= newDays ? days : newDays;
            removed.addAll(itineraryItemMapper.selectList(new LambdaQueryWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getItineraryId, itineraryId)
                    .eq(ItineraryItem::getDayIndex, surplusDay)
                    .eq(ItineraryItem::getItemType, ITEM_LODGING)));
            newNights = Math.max(0, newDays - 1);
        }
        String paramsBefore = itinerary.getParamsJson();
        int finalNights = newNights;
        transactionTemplate.executeWithoutResult(status -> {
            // 先删目标天住宿，腾出 (day_index, seq) 再前移后续天
            if (!removed.isEmpty()) {
                itineraryItemMapper.deleteByIds(removed.stream().map(ItineraryItem::getId).toList());
            }
            // 升序前移整天空天，避开唯一键
            for (int day = dayIndex + 1; day <= days; day++) {
                itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId)
                        .eq(ItineraryItem::getDayIndex, day)
                        .set(ItineraryItem::getDayIndex, day - 1));
            }
            itinerary.setDays(newDays);
            itinerary.setNights(finalNights);
            syncParamsDays(itinerary, newDays, finalNights);
            itineraryMapper.updateById(itinerary);
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId,
                structureSnapshot(days, oldNights, paramsBefore, List.of(), removed, null, dayIndex,
                        String.format("删除第 %d 天", dayIndex)));
        return detail(userId, itineraryId);
    }

    /** 清空某天的景点与餐饮：住宿和必去点保留；清空后只剩住宿，不再重算当天时刻 */
    public ItineraryDetailVO clearDay(Long userId, Long itineraryId, Integer dayIndex) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        int days = itinerary.getDays() == null ? 0 : itinerary.getDays();
        if (dayIndex == null || dayIndex < 1 || dayIndex > days) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        List<ItineraryItem> items = dayItems(itineraryId, dayIndex);
        List<ItineraryItem> removable = items.stream()
                .filter(item -> !ITEM_LODGING.equals(item.getItemType()))
                .filter(item -> !Integer.valueOf(1).equals(item.getLocked()))
                .toList();
        if (removable.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    String.format("第 %d 天没有可清空的点位", dayIndex));
        }
        String undoJson = undoSnapshot(dayIndex, itinerary, items,
                String.format("清空第 %d 天", dayIndex));
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.deleteByIds(removable.stream().map(ItineraryItem::getId).toList());
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 删除单个站点：住宿不允许直接删；必去点删除时同步移出参数快照。 */
    public ItineraryDetailVO deleteItem(Long userId, Long itineraryId, Long itemId) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (ITEM_LODGING.equals(item.getItemType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "住宿条目不能直接删除，请通过重新规划调整");
        }
        List<ItineraryItem> before = dayItems(itineraryId, item.getDayIndex());
        String undoJson = undoSnapshot(item.getDayIndex(), itinerary, before,
                String.format("删除第 %d 天的%s", item.getDayIndex(), poiName(item.getPoiId())));
        transactionTemplate.executeWithoutResult(status -> {
            if (item.getLocked() != null && item.getLocked() == 1) {
                syncMustVisit(itineraryId, itinerary.getParamsJson(), item.getPoiId(), false);
            }
            Long startPoiId = firstFromPoiId(before);
            itineraryItemMapper.deleteById(itemId);
            List<ItineraryItem> remaining = dayItems(itineraryId, item.getDayIndex());
            if (!remaining.isEmpty()) {
                resequenceDay(itineraryId, item.getDayIndex(), remaining);
                recalcDay(remaining, startPoiId, plannedDayStart(itinerary));
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 调整某天顺序：必须提交当天全量可移动条目，住宿始终留在末尾。 */
    public ItineraryDetailVO orderDay(Long userId, Long itineraryId, Integer dayIndex,
                                      OrderDayRequest request) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        if (dayIndex == null || dayIndex < 1 || dayIndex > itinerary.getDays()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        List<ItineraryItem> current = dayItems(itineraryId, dayIndex);
        List<ItineraryItem> movable = current.stream()
                .filter(item -> !ITEM_LODGING.equals(item.getItemType()))
                .toList();
        List<Long> ids = request.getItemIds();
        Set<Long> expected = movable.stream().map(ItineraryItem::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> submitted = new LinkedHashSet<>(ids);
        if (ids.size() != movable.size() || submitted.size() != ids.size()
                || !submitted.equals(expected)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请提交当天全部可移动条目的顺序");
        }
        Map<Long, ItineraryItem> byId = movable.stream()
                .collect(Collectors.toMap(ItineraryItem::getId, item -> item));
        List<ItineraryItem> ordered = new ArrayList<>();
        for (Long id : ids) ordered.add(byId.get(id));
        current.stream()
                .filter(item -> ITEM_LODGING.equals(item.getItemType()))
                .forEach(ordered::add);
        Long startPoiId = firstFromPoiId(current);
        String undoJson = undoSnapshot(dayIndex, itinerary, current,
                String.format("调整第 %d 天顺序", dayIndex));
        transactionTemplate.executeWithoutResult(status -> {
            resequenceDay(itineraryId, dayIndex, ordered);
            recalcDay(ordered, startPoiId, plannedDayStart(itinerary));
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 修改单个站点停留时长，改完重算当天时刻、交通与总量。 */
    public ItineraryDetailVO updateStay(Long userId, Long itineraryId, Long itemId,
                                        UpdateStayRequest request) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (ITEM_LODGING.equals(item.getItemType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "住宿条目不支持修改停留时长");
        }
        List<ItineraryItem> items = dayItems(itineraryId, item.getDayIndex());
        String undoJson = undoSnapshot(item.getDayIndex(), itinerary, items,
                String.format("把%s停留改为 %d 分钟", poiName(item.getPoiId()), request.getStayMinutes()));
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getStayMinutes, request.getStayMinutes()));
            if (!items.isEmpty()) {
                items.forEach(row -> {
                    if (Objects.equals(row.getId(), itemId)) {
                        row.setStayMinutes(request.getStayMinutes());
                    }
                });
                recalcDay(items, firstFromPoiId(items), plannedDayStart(itinerary));
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 调整住宿入住时间：入住与退房同一时刻，不改动其他条目 */
    public ItineraryDetailVO updateLodgingTime(Long userId, Long itineraryId, Long itemId, String arriveTime) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (!ITEM_LODGING.equals(item.getItemType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "只有住宿可以调整入住时间");
        }
        LocalTime time;
        try {
            time = LocalTime.parse(arriveTime);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM, "时间格式应为 HH:mm");
        }
        List<ItineraryItem> items = dayItems(itineraryId, item.getDayIndex());
        String undoJson = undoSnapshot(item.getDayIndex(), itinerary, items,
                String.format("第 %d 天入住时间改为 %s", item.getDayIndex(), arriveTime));
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getArriveTime, time)
                    .set(ItineraryItem::getLeaveTime, time)
                    .set(ItineraryItem::getStayMinutes, 0));
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 修改单段交通方式：按已有距离估算时长与费用，然后顺延当天后续时刻 */
    public ItineraryDetailVO updateTravelMode(Long userId, Long itineraryId, Long itemId, String mode) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (mode == null || !TRAVEL_MODES.contains(mode)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "不支持的交通方式");
        }
        List<ItineraryItem> items = dayItems(itineraryId, item.getDayIndex());
        String undoJson = undoSnapshot(item.getDayIndex(), itinerary, items,
                String.format("把到%s的交通改为%s", poiName(item.getPoiId()), travelModeLabel(mode)));
        transactionTemplate.executeWithoutResult(status -> {
            TravelEstimate estimate = estimateLeg(nvlZero(item.getTravelDistanceM()), mode);
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getTravelMode, mode)
                    .set(ItineraryItem::getTravelMinutes, estimate.minutes())
                    .set(ItineraryItem::getTravelCost, estimate.cost()));
            LocalTime depart = plannedDayStart(itinerary);
            shiftDayTimes(dayItems(itineraryId, item.getDayIndex()),
                    depart == null ? LocalTime.of(9, 0) : depart);
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 修改某天全部路段的交通方式：按下已存距离估算，随后顺延当天时刻 */
    public ItineraryDetailVO updateDayTravelMode(Long userId, Long itineraryId, Integer dayIndex, String mode) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        int days = itinerary.getDays() == null ? 0 : itinerary.getDays();
        if (dayIndex == null || dayIndex < 1 || dayIndex > days) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        if (mode == null || !TRAVEL_MODES.contains(mode)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "不支持的交通方式");
        }
        List<ItineraryItem> items = dayItems(itineraryId, dayIndex);
        if (items.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "当天还没有点位");
        }
        String undoJson = undoSnapshot(dayIndex, itinerary, items,
                String.format("第 %d 天全部交通改为%s", dayIndex, travelModeLabel(mode)));
        transactionTemplate.executeWithoutResult(status -> {
            for (int i = 1; i < items.size(); i++) {
                ItineraryItem row = items.get(i);
                TravelEstimate estimate = estimateLeg(nvlZero(row.getTravelDistanceM()), mode);
                itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getId, row.getId())
                        .set(ItineraryItem::getTravelMode, mode)
                        .set(ItineraryItem::getTravelMinutes, estimate.minutes())
                        .set(ItineraryItem::getTravelCost, estimate.cost()));
                row.setTravelMode(mode);
                row.setTravelMinutes(estimate.minutes());
                row.setTravelCost(estimate.cost());
            }
            LocalTime depart = plannedDayStart(itinerary);
            shiftDayTimes(items, depart == null ? LocalTime.of(9, 0) : depart);
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 单段交通用时与费用估算；距离为 0 时返回 0 */
    private static TravelEstimate estimateLeg(int distance, String mode) {
        if (distance <= 0) {
            return new TravelEstimate(0, BigDecimal.ZERO);
        }
        int minutes;
        BigDecimal cost = BigDecimal.ZERO;
        double km = distance / 1000.0;
        if ("walk".equals(mode)) {
            // 步行约 4.8 km/h
            minutes = Math.max(1, (int) Math.ceil(distance / 80.0));
        } else if ("cycling".equals(mode)) {
            // 骑行约 15 km/h
            minutes = Math.max(1, (int) Math.ceil(distance / 250.0));
        } else if ("self_drive".equals(mode)) {
            // 自驾约 40 km/h，油费 1 元/公里
            minutes = Math.max(1, (int) Math.ceil(distance / 667.0));
            cost = BigDecimal.valueOf(km).setScale(2, RoundingMode.HALF_UP);
        } else if ("driving".equals(mode)) {
            // 打车约 30 km/h，起步费 10 元 + 2.5 元/公里
            minutes = Math.max(1, (int) Math.ceil(distance / 500.0));
            cost = BigDecimal.valueOf(10 + 2.5 * km).setScale(2, RoundingMode.HALF_UP);
        } else {
            // 公交地铁约 18 km/h + 8 分钟候车
            minutes = Math.max(2, (int) Math.ceil(distance / 300.0) + 8);
            cost = BigDecimal.valueOf(Math.max(2, 0.25 * km)).setScale(2, RoundingMode.HALF_UP);
        }
        return new TravelEstimate(minutes, cost);
    }

    private record TravelEstimate(int minutes, BigDecimal cost) {
    }

    /** 按现有各段交通时长顺延当天时刻，不重新请求路径规划 */
    private void shiftDayTimes(List<ItineraryItem> items, LocalTime depart) {
        LocalTime cursor = depart;
        for (ItineraryItem row : items) {
            LocalTime arrive = cursor.plusMinutes(nvlZero(row.getTravelMinutes()));
            LocalTime leave = arrive.plusMinutes(nvlZero(row.getStayMinutes()));
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, row.getId())
                    .set(ItineraryItem::getArriveTime, arrive)
                    .set(ItineraryItem::getLeaveTime, leave));
            cursor = leave;
        }
    }

    /** 换酒店后只重算从上一站到酒店这一段；路径服务不可用时保留原值 */
    private void recalcLodgingLeg(Long itemId, Poi hotel) {
        if (hotel == null || hotel.getLng() == null || hotel.getLat() == null) {
            return;
        }
        try {
            ItineraryItem item = itineraryItemMapper.selectById(itemId);
            if (item == null) {
                return;
            }
            Poi from = item.getFromPoiId() != null && item.getFromPoiId() > 0
                    ? poiMapper.selectById(item.getFromPoiId()) : null;
            double fromLng = from != null && from.getLng() != null ? from.getLng().doubleValue() : CITY_CENTER_LNG;
            double fromLat = from != null && from.getLat() != null ? from.getLat().doubleValue() : CITY_CENTER_LAT;
            List<AlgoLegsResponse.Leg> legs = algoClient.legs(new AlgoLegsRequest(List.of(
                    new AlgoLegsRequest.Leg(fromLng, fromLat,
                            hotel.getLng().doubleValue(), hotel.getLat().doubleValue()))))
                    .map(AlgoLegsResponse::legs).orElse(null);
            if (legs == null || legs.isEmpty()) {
                return;
            }
            AlgoLegsResponse.Leg leg = legs.get(0);
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getTravelMinutes, leg.minutes() == null ? 0 : leg.minutes())
                    .set(ItineraryItem::getTravelDistanceM, leg.distanceM() == null ? 0 : leg.distanceM())
                    .set(ItineraryItem::getTravelCost, decimalOrZero(leg.cost()))
                    .set(ItineraryItem::getTravelMode, leg.mode() == null ? "estimate" : leg.mode()));
        } catch (Exception ignored) {
            // 路径服务不可用时保留原路段
        }
    }

    /** 跨天移动点位：只支持景点/餐饮，目标天插到住宿之前，两天都重排并重算 */
    public ItineraryDetailVO moveItem(Long userId, Long itineraryId, Long itemId, Integer targetDayIndex) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        int days = itinerary.getDays() == null ? 0 : itinerary.getDays();
        ItineraryItem item = requireItem(itineraryId, itemId);
        if (ITEM_LODGING.equals(item.getItemType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "住宿不支持跨天移动");
        }
        if (targetDayIndex == null || targetDayIndex < 1 || targetDayIndex > days) {
            throw new BizException(ErrorCode.INVALID_PARAM, "目标天数超出行程范围");
        }
        int fromDay = item.getDayIndex();
        if (fromDay == targetDayIndex) {
            throw new BizException(ErrorCode.INVALID_PARAM, "点位已在目标天");
        }
        List<ItineraryItem> fromItems = dayItems(itineraryId, fromDay);
        List<ItineraryItem> toItems = dayItems(itineraryId, targetDayIndex);
        String undoJson = moveSnapshot(fromDay, targetDayIndex, itinerary.getParamsJson(), fromItems, toItems,
                String.format("把%s从第 %d 天移到第 %d 天", poiName(item.getPoiId()), fromDay, targetDayIndex));
        boolean mustVisit = Integer.valueOf(1).equals(item.getLocked());
        transactionTemplate.executeWithoutResult(status -> {
            // 先落到目标天的临时序号，避免 (day_index, seq) 冲突
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, itemId)
                    .set(ItineraryItem::getDayIndex, targetDayIndex)
                    .set(ItineraryItem::getSeq, 9999));
            item.setDayIndex(targetDayIndex);
            item.setSeq(9999);

            resequenceDay(itineraryId, fromDay, dayItems(itineraryId, fromDay));

            List<ItineraryItem> toOrdered = new ArrayList<>(dayItems(itineraryId, targetDayIndex));
            toOrdered.removeIf(row -> Objects.equals(row.getId(), itemId));
            int insertAt = 0;
            while (insertAt < toOrdered.size()
                    && !ITEM_LODGING.equals(toOrdered.get(insertAt).getItemType())) {
                insertAt++;
            }
            toOrdered.add(insertAt, item);
            resequenceDay(itineraryId, targetDayIndex, toOrdered);

            recalcDayIfNeeded(dayItems(itineraryId, fromDay), itinerary);
            recalcDayIfNeeded(dayItems(itineraryId, targetDayIndex), itinerary);
            if (mustVisit) {
                syncMustVisitByDayForMove(itinerary, itineraryId, item.getPoiId(), fromDay, targetDayIndex);
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return detail(userId, itineraryId);
    }

    /** 撤销最近一次手动编辑 */
    public ItineraryDetailVO undoEdit(Long userId, Long itineraryId) {
        return undoEdit(userId, itineraryId, 1);
    }

    /**
     * 撤销最近 steps 步（steps=3 表示回退到第 3 步执行之前）。
     * 复合快照（多动作合并）按内部步骤逆序恢复；实际步数不足时按可用的全部回退。
     */
    public ItineraryDetailVO undoEdit(Long userId, Long itineraryId, int steps) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        String key = undoKey(userId, itineraryId);
        try {
            pruneExpired(key);
        } catch (Exception ignored) {
            // 清理失败不阻塞撤销
        }
        int target = Math.max(1, Math.min(steps, UNDO_MAX_STEPS));
        List<String> popped = new ArrayList<>();
        for (int i = 0; i < target; i++) {
            String json = redisTemplate.opsForList().leftPop(key);
            if (json == null || json.isBlank()) {
                break;
            }
            popped.add(json);
        }
        if (popped.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "没有可撤销的修改");
        }
        List<ItineraryUndoSnapshot> snapshots = new ArrayList<>();
        List<String> validJson = new ArrayList<>();
        for (String json : popped) {
            try {
                snapshots.add(objectMapper.readValue(json, ItineraryUndoSnapshot.class));
                validJson.add(json);
            } catch (Exception e) {
                // 单条损坏时丢弃该步，继续回退其余有效步骤
                log.warn("撤销记录损坏已跳过 itineraryId={}", itineraryId);
            }
        }
        if (snapshots.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "撤销记录已失效");
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                // popped 已是「新→旧」，按顺序逐步恢复
                for (ItineraryUndoSnapshot snapshot : snapshots) {
                    applySnapshot(itineraryId, itinerary, snapshot);
                }
                recalcTotals(itineraryId);
            });
        } catch (RuntimeException e) {
            // 数据库回滚后把有效撤销记录放回，用户可稍后重试
            for (int i = validJson.size() - 1; i >= 0; i--) {
                redisTemplate.opsForList().leftPush(key, validJson.get(i));
            }
            throw e;
        }
        return detail(userId, itineraryId);
    }

    /** 撤销历史：按时间倒序返回最近 8 步的可读描述与整份记录剩余有效期 */
    public ItineraryUndoHistoryVO undoHistory(Long userId, Long itineraryId) {
        requireOwned(userId, itineraryId);
        ItineraryUndoHistoryVO vo = new ItineraryUndoHistoryVO();
        String key = undoKey(userId, itineraryId);
        List<String> list;
        try {
            pruneExpired(key);
            list = redisTemplate.opsForList().range(key, 0, UNDO_MAX_STEPS - 1);
        } catch (Exception e) {
            return vo;
        }
        if (list == null || list.isEmpty()) {
            return vo;
        }
        for (int i = 0; i < list.size(); i++) {
            ItineraryUndoHistoryVO.Step step = new ItineraryUndoHistoryVO.Step();
            step.setIndex(i + 1);
            try {
                ItineraryUndoSnapshot snapshot = objectMapper.readValue(list.get(i), ItineraryUndoSnapshot.class);
                step.setKind(snapshot.getKind());
                step.setLabel(describeSnapshot(snapshot));
            } catch (Exception e) {
                step.setKind("INVALID");
                step.setLabel("记录已失效");
                step.setInvalid(true);
            }
            vo.getSteps().add(step);
        }
        vo.setExpiresIn(undoExpiresIn(userId, itineraryId));
        return vo;
    }

    /** 按快照恢复一步；复合快照逆序恢复内部各步 */
    private void applySnapshot(Long itineraryId, Itinerary itinerary, ItineraryUndoSnapshot snapshot) {
        if (UNDO_COMPOSITE.equals(snapshot.getKind())) {
            List<ItineraryUndoSnapshot> steps = snapshot.getSteps();
            if (steps != null) {
                for (int i = steps.size() - 1; i >= 0; i--) {
                    applySnapshot(itineraryId, itinerary, steps.get(i));
                }
            }
            return;
        }
        if (UNDO_STRUCTURE.equals(snapshot.getKind())) {
            restoreStructure(itineraryId, itinerary, snapshot);
        } else if (UNDO_MOVE.equals(snapshot.getKind())) {
            restoreMove(itineraryId, itinerary, snapshot);
        } else {
            if (snapshot.getDayIndex() != null && snapshot.getItems() != null) {
                restoreDayInPlace(itineraryId, itinerary, snapshot);
            }
            if (snapshot.getParamsJson() != null) {
                itinerary.setParamsJson(snapshot.getParamsJson());
                itineraryMapper.updateById(itinerary);
            }
        }
    }

    /** 历史记录缺 label 时按快照内容兜底描述 */
    private String describeSnapshot(ItineraryUndoSnapshot snapshot) {
        if (StringUtils.hasText(snapshot.getLabel())) {
            return snapshot.getLabel();
        }
        if (UNDO_COMPOSITE.equals(snapshot.getKind())) {
            return "多步修改";
        }
        if (UNDO_STRUCTURE.equals(snapshot.getKind())) {
            if (snapshot.getInsertedDay() != null) {
                return String.format("添加第 %d 天", snapshot.getInsertedDay());
            }
            if (snapshot.getRemovedDay() != null) {
                return String.format("删除第 %d 天", snapshot.getRemovedDay());
            }
            return "调整行程天数";
        }
        if (UNDO_MOVE.equals(snapshot.getKind())) {
            return String.format("把点位从第 %d 天移到第 %d 天",
                    snapshot.getFromDay(), snapshot.getToDay());
        }
        return snapshot.getDayIndex() == null
                ? "编辑行程" : String.format("调整第 %d 天", snapshot.getDayIndex());
    }

    private String undoKey(Long userId, Long itineraryId) {
        return UNDO_PREFIX + userId + ":" + itineraryId;
    }

    /** 撤销描述里的点位名称；缺失时退回「该点位」。小型 LRU 缓存避免批量操作重复查库 */
    private String poiName(Long poiId) {
        if (poiId == null || poiId <= 0) {
            return "该点位";
        }
        String cached = poiNameCache.get(poiId);
        if (cached != null) {
            return cached.isEmpty() ? "该点位" : "「" + cached + "」";
        }
        Poi poi = poiMapper.selectById(poiId);
        String name = poi == null || !StringUtils.hasText(poi.getName()) ? "" : poi.getName();
        poiNameCache.put(poiId, name);
        return name.isEmpty() ? "该点位" : "「" + name + "」";
    }

    /** 撤销描述里的交通方式中文名 */
    private static String travelModeLabel(String mode) {
        if (mode == null) return "未指定方式";
        return switch (mode) {
            case "walk" -> "步行";
            case "cycling" -> "骑行";
            case "driving" -> "打车";
            case "transit" -> "公交地铁";
            case "self_drive" -> "自驾";
            default -> mode;
        };
    }

    private int undoCount(Long userId, Long itineraryId) {
        try {
            String key = undoKey(userId, itineraryId);
            pruneExpired(key);
            Long size = redisTemplate.opsForList().size(key);
            return size == null ? 0 : size.intValue();
        } catch (Exception e) {
            // 撤销状态只影响入口展示，缓存异常时按不可撤销处理
            return 0;
        }
    }

    /** 回滚结构性变更：删除本次新增、把插入/删除造成的天序号移动移回，并恢复被删条目 */
    private void restoreStructure(Long itineraryId, Itinerary itinerary, ItineraryUndoSnapshot snapshot) {
        Integer days = snapshot.getDays();
        Integer insertedDay = snapshot.getInsertedDay();
        Integer removedDay = snapshot.getRemovedDay();
        if (insertedDay != null) {
            // 撤销插入：删除新天残留与本次新增条目，后续天整体前移
            itineraryItemMapper.delete(new LambdaQueryWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getItineraryId, itineraryId)
                    .eq(ItineraryItem::getDayIndex, insertedDay));
            if (snapshot.getItemIds() != null && !snapshot.getItemIds().isEmpty()) {
                itineraryItemMapper.deleteByIds(snapshot.getItemIds());
            }
            int maxDay = (days == null ? insertedDay : days) + 1;
            for (int day = insertedDay + 1; day <= maxDay; day++) {
                itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId)
                        .eq(ItineraryItem::getDayIndex, day)
                        .set(ItineraryItem::getDayIndex, day - 1));
            }
        } else if (snapshot.getItemIds() != null && !snapshot.getItemIds().isEmpty()) {
            itineraryItemMapper.deleteByIds(snapshot.getItemIds());
        }
        if (removedDay != null && days != null) {
            // 撤销删除：后续天整体后移，腾出被删的那一天
            for (int day = days; day > removedDay; day--) {
                itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId)
                        .eq(ItineraryItem::getDayIndex, day - 1)
                        .set(ItineraryItem::getDayIndex, day));
            }
        }
        if (snapshot.getItems() != null && !snapshot.getItems().isEmpty()) {
            for (ItineraryItem row : snapshot.getItems()) {
                // 被删除天的条目已不存在，插入时保留原 ID
                itineraryItemMapper.insert(row);
            }
        }
        if (days != null && days > 0) {
            itineraryItemMapper.delete(new LambdaQueryWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getItineraryId, itineraryId)
                    .gt(ItineraryItem::getDayIndex, days));
            itinerary.setDays(days);
        }
        if (snapshot.getNights() != null) {
            itinerary.setNights(snapshot.getNights());
        }
        if (snapshot.getParamsJson() != null) {
            itinerary.setParamsJson(snapshot.getParamsJson());
        }
        itineraryMapper.updateById(itinerary);
    }

    private String structureSnapshot(int days, int nights, String paramsJson,
                                     List<Long> itemIds, List<ItineraryItem> removedItems,
                                     Integer insertedDay, Integer removedDay, String label) {
        try {
            ItineraryUndoSnapshot snapshot = new ItineraryUndoSnapshot();
            snapshot.setKind(UNDO_STRUCTURE);
            snapshot.setCreatedAt(System.currentTimeMillis());
            snapshot.setLabel(label);
            snapshot.setDays(days);
            snapshot.setNights(nights);
            snapshot.setParamsJson(paramsJson);
            snapshot.setItemIds(itemIds);
            snapshot.setItems(removedItems);
            snapshot.setInsertedDay(insertedDay);
            snapshot.setRemovedDay(removedDay);
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return null;
        }
    }

    /** 当天最后一条住宿，用于中间插入天时复制到新天 */
    private ItineraryItem dayLodging(Long itineraryId, int dayIndex) {
        List<ItineraryItem> items = dayItems(itineraryId, dayIndex);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (ITEM_LODGING.equals(items.get(i).getItemType())) {
                return items.get(i);
            }
        }
        return null;
    }

    private String moveSnapshot(int fromDay, int toDay, String paramsJson,
                                List<ItineraryItem> fromItems, List<ItineraryItem> toItems,
                                String label) {
        try {
            ItineraryUndoSnapshot snapshot = new ItineraryUndoSnapshot();
            snapshot.setKind(UNDO_MOVE);
            snapshot.setCreatedAt(System.currentTimeMillis());
            snapshot.setLabel(label);
            snapshot.setFromDay(fromDay);
            snapshot.setToDay(toDay);
            snapshot.setParamsJson(paramsJson);
            snapshot.setFromItems(fromItems);
            snapshot.setToItems(toItems);
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return null;
        }
    }

    /** 按快照原地恢复当天：优先保留条目 ID，只更新或补回缺失条目 */
    private void restoreDayInPlace(Long itineraryId, Itinerary itinerary, ItineraryUndoSnapshot snapshot) {
        int dayIndex = snapshot.getDayIndex();
        List<ItineraryItem> current = dayItems(itineraryId, dayIndex);
        Map<Long, ItineraryItem> currentById = new HashMap<>();
        for (ItineraryItem row : current) {
            if (row.getId() != null) {
                currentById.put(row.getId(), row);
            }
        }
        Set<Long> snapshotIds = new HashSet<>();
        for (ItineraryItem row : snapshot.getItems()) {
            if (row.getId() != null) {
                snapshotIds.add(row.getId());
            }
        }
        List<Long> removed = new ArrayList<>();
        for (ItineraryItem row : current) {
            if (row.getId() != null && !snapshotIds.contains(row.getId())) {
                removed.add(row.getId());
            }
        }
        if (!removed.isEmpty()) {
            itineraryItemMapper.deleteByIds(removed);
        }
        // 先把当天剩余条目的 seq 挪开，避免恢复原 seq 时唯一键冲突
        itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                .eq(ItineraryItem::getItineraryId, itineraryId)
                .eq(ItineraryItem::getDayIndex, dayIndex)
                .setSql("seq = seq + 1000"));
        for (ItineraryItem row : snapshot.getItems()) {
            if (row.getId() != null && currentById.containsKey(row.getId())) {
                itineraryItemMapper.updateById(row);
            } else {
                itineraryItemMapper.insert(row);
            }
        }
        List<ItineraryItem> restored = dayItems(itineraryId, dayIndex);
        if (!restored.isEmpty()) {
            recalcDay(restored, firstFromPoiId(restored), plannedDayStart(itinerary));
        }
    }

    /** 回滚跨天移动：按快照原地恢复两天条目，保留条目 ID，并恢复必去参数 */
    private void restoreMove(Long itineraryId, Itinerary itinerary, ItineraryUndoSnapshot snapshot) {
        List<Integer> dayIndexes = new ArrayList<>();
        if (snapshot.getFromDay() != null) {
            dayIndexes.add(snapshot.getFromDay());
        }
        if (snapshot.getToDay() != null && !dayIndexes.contains(snapshot.getToDay())) {
            dayIndexes.add(snapshot.getToDay());
        }
        List<ItineraryItem> all = new ArrayList<>();
        if (snapshot.getFromItems() != null) {
            all.addAll(snapshot.getFromItems());
        }
        if (snapshot.getToItems() != null) {
            all.addAll(snapshot.getToItems());
        }
        Set<Long> snapshotIds = new HashSet<>();
        Map<Long, ItineraryItem> currentById = new HashMap<>();
        for (Integer day : dayIndexes) {
            for (ItineraryItem row : dayItems(itineraryId, day)) {
                if (row.getId() != null) {
                    currentById.put(row.getId(), row);
                }
            }
        }
        for (ItineraryItem row : all) {
            if (row.getId() != null) {
                snapshotIds.add(row.getId());
            }
        }
        List<Long> removed = new ArrayList<>();
        for (Long id : currentById.keySet()) {
            if (!snapshotIds.contains(id)) {
                removed.add(id);
            }
        }
        if (!removed.isEmpty()) {
            itineraryItemMapper.deleteByIds(removed);
        }
        for (Integer day : dayIndexes) {
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getItineraryId, itineraryId)
                    .eq(ItineraryItem::getDayIndex, day)
                    .setSql("seq = seq + 1000"));
        }
        for (ItineraryItem row : all) {
            if (row.getId() != null && currentById.containsKey(row.getId())) {
                itineraryItemMapper.updateById(row);
            } else {
                itineraryItemMapper.insert(row);
            }
        }
        for (Integer day : dayIndexes) {
            recalcDayIfNeeded(dayItems(itineraryId, day), itinerary);
        }
        if (snapshot.getParamsJson() != null) {
            itinerary.setParamsJson(snapshot.getParamsJson());
            itineraryMapper.updateById(itinerary);
        }
    }

    /** 只剩住宿或空天时保留原有时间，不做重算 */
    private void recalcDayIfNeeded(List<ItineraryItem> items, Itinerary itinerary) {
        if (items.isEmpty()) {
            return;
        }
        if (items.size() == 1 && ITEM_LODGING.equals(items.get(0).getItemType())) {
            return;
        }
        recalcDay(items, firstFromPoiId(items), plannedDayStart(itinerary));
    }

    /** 必去点跨天移动时，同步参数快照里的按天必去 */
    private void syncMustVisitByDayForMove(Itinerary itinerary, Long itineraryId, Long poiId,
                                           int fromDay, int toDay) {
        if (poiId == null || poiId <= 0) {
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>(parseParams(itinerary.getParamsJson()));
        Object raw = params.get("mustVisitByDay");
        if (!(raw instanceof List<?> rawDays)) {
            return;
        }
        List<List<Long>> byDay = new ArrayList<>();
        for (Object value : rawDays) {
            List<Long> ids = new ArrayList<>();
            if (value instanceof List<?> list) {
                for (Object v : list) {
                    if (v instanceof Number number) {
                        ids.add(number.longValue());
                    }
                }
            }
            byDay.add(ids);
        }
        if (fromDay < 1 || toDay < 1 || fromDay > byDay.size() || toDay > byDay.size()) {
            return;
        }
        byDay.get(fromDay - 1).removeIf(id -> Objects.equals(id, poiId));
        List<Long> target = byDay.get(toDay - 1);
        if (!target.contains(poiId)) {
            target.add(poiId);
        }
        params.put("mustVisitByDay", byDay);
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, itineraryId)
                .set(Itinerary::getParamsJson, toJson(params)));
    }

    /** 最后一天往前找最近一条住宿，用于加天时补到原最后一天 */
    private ItineraryItem lastLodging(Long itineraryId, int lastDay) {
        for (int day = lastDay; day >= 1; day--) {
            List<ItineraryItem> items = dayItems(itineraryId, day);
            for (int i = items.size() - 1; i >= 0; i--) {
                if (ITEM_LODGING.equals(items.get(i).getItemType())) {
                    return items.get(i);
                }
            }
        }
        return null;
    }

    /** 补住宿的到达时间：当天最晚离开时间；当天没有站点时沿用原酒店时间 */
    private LocalTime lastLeaveTime(List<ItineraryItem> items, LocalTime fallback) {
        LocalTime value = null;
        for (ItineraryItem item : items) {
            if (ITEM_LODGING.equals(item.getItemType()) || item.getLeaveTime() == null) {
                continue;
            }
            if (value == null || item.getLeaveTime().isAfter(value)) {
                value = item.getLeaveTime();
            }
        }
        return value == null ? fallback : value;
    }

    /** 参数快照里已有 days/nights 时同步新值，避免重新规划仍按旧天数 */
    private void syncParamsDays(Itinerary itinerary, int days, int nights) {
        Map<String, Object> params = parseParams(itinerary.getParamsJson());
        if (params.isEmpty()) {
            return;
        }
        Map<String, Object> next = new LinkedHashMap<>(params);
        boolean changed = false;
        if (next.containsKey("days")) {
            next.put("days", days);
            changed = true;
        }
        if (next.containsKey("nights")) {
            next.put("nights", nights);
            changed = true;
        }
        if (changed) {
            itinerary.setParamsJson(toJson(next));
        }
    }

    private String undoSnapshot(Integer dayIndex, Itinerary itinerary, List<ItineraryItem> items,
                                String label) {
        try {
            ItineraryUndoSnapshot snapshot = new ItineraryUndoSnapshot();
            snapshot.setKind(UNDO_DAY);
            snapshot.setCreatedAt(System.currentTimeMillis());
            snapshot.setLabel(label);
            snapshot.setDayIndex(dayIndex);
            snapshot.setParamsJson(itinerary.getParamsJson());
            snapshot.setItems(new ArrayList<>(items));
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return null;
        }
    }

    private int undoExpiresIn(Long userId, Long itineraryId) {
        try {
            String key = undoKey(userId, itineraryId);
            pruneExpired(key);
            List<String> tail = redisTemplate.opsForList().range(key, -1, -1);
            if (tail == null || tail.isEmpty()) {
                return 0;
            }
            try {
                ItineraryUndoSnapshot oldest = objectMapper.readValue(tail.get(0), ItineraryUndoSnapshot.class);
                if (oldest.getCreatedAt() != null) {
                    long remaining = UNDO_TTL.toMillis()
                            - (System.currentTimeMillis() - oldest.getCreatedAt());
                    return (int) Math.max(0, Math.min(remaining / 1000, UNDO_TTL.toSeconds()));
                }
            } catch (Exception ignored) {
                // 坏记录按 key 的 TTL 兜底
            }
            Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
            return ttl == null || ttl < 0 ? 0 : ttl.intValue();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 移除超过有效期的最旧步骤；列表右端最旧 */
    private void pruneExpired(String key) {
        long deadline = System.currentTimeMillis() - UNDO_TTL.toMillis();
        for (int i = 0; i < UNDO_MAX_STEPS; i++) {
            List<String> tail = redisTemplate.opsForList().range(key, -1, -1);
            if (tail == null || tail.isEmpty()) {
                return;
            }
            try {
                ItineraryUndoSnapshot oldest = objectMapper.readValue(tail.get(0), ItineraryUndoSnapshot.class);
                if (oldest.getCreatedAt() == null || oldest.getCreatedAt() >= deadline) {
                    return;
                }
            } catch (Exception ignored) {
                // 损坏记录直接清掉
            }
            redisTemplate.opsForList().rightPop(key);
        }
    }

    private void storeUndo(Long userId, Long itineraryId, String json) {
        if (json == null) return;
        // 助手多动作执行期间先收集，最后合并成一步；直接编辑仍即时入栈
        UndoBatch batch = UNDO_BATCH.get();
        if (batch != null) {
            batch.snapshots.add(json);
            return;
        }
        pushUndo(userId, itineraryId, json);
    }

    private void pushUndo(Long userId, Long itineraryId, String json) {
        try {
            String key = undoKey(userId, itineraryId);
            redisTemplate.opsForList().leftPush(key, json);
            redisTemplate.opsForList().trim(key, 0, UNDO_MAX_STEPS - 1);
            redisTemplate.expire(key, UNDO_TTL);
        } catch (Exception ignored) {
            // 撤销只是兜底能力，缓存不可用不影响正常编辑
        }
    }

    /** 开始收集一次多动作编辑的撤销快照；label 作为合并步骤的描述 */
    public void beginUndoBatch(String label) {
        UNDO_BATCH.set(new UndoBatch(label == null ? "" : label, UUID.randomUUID().toString()));
    }

    /** 当前线程撤销批次的批次号，供暂停/继续场景关联 */
    public String currentUndoBatchId() {
        UndoBatch batch = UNDO_BATCH.get();
        return batch == null ? null : batch.batchId;
    }

    /**
     * 同名候选暂停后继续执行时，把暂停前已提交的一步撤销合并进来，避免一句话被拆成两步。
     * 仅当撤销栈顶恰好是本批次时才合并。
     */
    public void mergeUndoBatch(Long userId, Long itineraryId, String batchId) {
        UndoBatch batch = UNDO_BATCH.get();
        if (batch == null || batchId == null || batchId.isBlank()) {
            return;
        }
        try {
            String key = undoKey(userId, itineraryId);
            String json = redisTemplate.opsForList().index(key, 0);
            if (json == null) {
                return;
            }
            ItineraryUndoSnapshot previous = objectMapper.readValue(json, ItineraryUndoSnapshot.class);
            if (!UNDO_COMPOSITE.equals(previous.getKind()) || !batchId.equals(previous.getBatchId())) {
                return;
            }
            List<ItineraryUndoSnapshot> steps = previous.getSteps();
            if (steps == null || steps.isEmpty()) {
                return;
            }
            redisTemplate.opsForList().leftPop(key);
            List<String> seed = new ArrayList<>();
            for (ItineraryUndoSnapshot step : steps) {
                seed.add(objectMapper.writeValueAsString(step));
            }
            batch.snapshots.addAll(0, seed);
            if (StringUtils.hasText(previous.getLabel())) {
                batch.label = previous.getLabel();
            }
            batch.batchId = batchId;
        } catch (Exception e) {
            log.warn("合并暂停前撤销批次失败 itineraryId={}", itineraryId, e);
        }
    }

    /** 结束收集：把本次所有子快照合并成一步写入 Redis；没有实际修改时不落记录 */
    public void commitUndoBatch(Long userId, Long itineraryId) {
        UndoBatch batch = UNDO_BATCH.get();
        UNDO_BATCH.remove();
        if (batch == null || batch.snapshots.isEmpty()) return;
        try {
            ItineraryUndoSnapshot composite = new ItineraryUndoSnapshot();
            composite.setKind(UNDO_COMPOSITE);
            composite.setLabel(batch.label);
            composite.setBatchId(batch.batchId);
            composite.setCreatedAt(System.currentTimeMillis());
            List<ItineraryUndoSnapshot> steps = new ArrayList<>();
            for (String json : batch.snapshots) {
                try {
                    steps.add(objectMapper.readValue(json, ItineraryUndoSnapshot.class));
                } catch (Exception ignored) {
                    // 单个子快照损坏不影响其余步骤
                }
            }
            if (steps.isEmpty()) return;
            composite.setSteps(steps);
            pushUndo(userId, itineraryId, objectMapper.writeValueAsString(composite));
        } catch (Exception ignored) {
            // 合并失败时放弃这一步撤销，不影响已完成的编辑
        }
    }

    /** 多动作中途失败：逆序恢复本次已生效的步骤，并丢弃这些撤销快照 */
    public void rollbackUndoBatch(Long userId, Long itineraryId) {
        UndoBatch batch = UNDO_BATCH.get();
        UNDO_BATCH.remove();
        if (batch == null || batch.snapshots.isEmpty()) return;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Itinerary itinerary = itineraryMapper.selectById(itineraryId);
                if (itinerary == null) {
                    return;
                }
                for (int i = batch.snapshots.size() - 1; i >= 0; i--) {
                    try {
                        ItineraryUndoSnapshot snapshot = objectMapper.readValue(
                                batch.snapshots.get(i), ItineraryUndoSnapshot.class);
                        applySnapshot(itineraryId, itinerary, snapshot);
                    } catch (Exception e) {
                        log.warn("回滚多动作第 {} 步失败 itineraryId={}", i + 1, itineraryId, e);
                    }
                }
                recalcTotals(itineraryId);
            });
        } catch (Exception e) {
            // 回滚失败不覆盖原始异常，前端仍会收到本次失败原因
            log.warn("回滚多动作失败 itineraryId={}", itineraryId, e);
        }
    }

    private List<ItineraryItem> dayItems(Long itineraryId, Integer dayIndex) {
        return itineraryItemMapper.selectList(new LambdaQueryWrapper<ItineraryItem>()
                .eq(ItineraryItem::getItineraryId, itineraryId)
                .eq(ItineraryItem::getDayIndex, dayIndex)
                .orderByAsc(ItineraryItem::getSeq));
    }

    /** 参数快照里的出发时间（HH:mm）；缺失或格式异常时返回 null，退回按首条推算 */
    private LocalTime plannedDayStart(Itinerary itinerary) {
        Object value = parseParams(itinerary.getParamsJson()).get("dayStart");
        if (value == null) return null;
        try {
            return LocalTime.parse(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    /** 当天原始起点：首条的 fromPoiId（0=城市中心） */
    private Long firstFromPoiId(List<ItineraryItem> items) {
        if (items.isEmpty()) return 0L;
        return items.get(0).getFromPoiId() == null ? 0L : items.get(0).getFromPoiId();
    }

    /** 重排当天 seq：先整体后移避开唯一键，再写最终序号并同步内存值。 */
    private void resequenceDay(Long itineraryId, Integer dayIndex, List<ItineraryItem> ordered) {
        itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                .eq(ItineraryItem::getItineraryId, itineraryId)
                .eq(ItineraryItem::getDayIndex, dayIndex)
                .setSql("seq = seq + 1000"));
        int seq = 1;
        for (ItineraryItem item : ordered) {
            itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getId, item.getId())
                    .set(ItineraryItem::getSeq, seq));
            item.setSeq(seq);
            seq++;
        }
    }

    /**
     * 放松指定一天：移除末尾至多 3 个未锁定景点，保留餐饮、住宿与跨天安排。
     */
    public DayRelaxResult relaxDay(Long userId, Long itineraryId, Integer dayIndex, boolean confirmed) {
        return removeDayPoints(userId, itineraryId, dayIndex, 3, confirmed);
    }

    /**
     * 移除指定天末尾至多 count 个未锁定景点，保留餐饮、住宿与跨天安排。
     * confirmed=false 只返回预览；确认后才删除并重算当天交通与总汇总。
     */
    public DayRelaxResult removeDayPoints(Long userId, Long itineraryId, Integer dayIndex,
                                          int count, boolean confirmed) {
        Itinerary itinerary = requireOwned(userId, itineraryId);
        if (dayIndex == null || dayIndex < 1 || dayIndex > itinerary.getDays()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
        }
        int limit = Math.max(1, Math.min(count, 10));
        List<ItineraryItem> items = itineraryItemMapper.selectList(
                new LambdaQueryWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId)
                        .eq(ItineraryItem::getDayIndex, dayIndex)
                        .orderByDesc(ItineraryItem::getSeq));
        List<ItineraryItem> candidates = items.stream()
                .filter(item -> "visit".equals(item.getItemType()))
                .filter(item -> item.getLocked() == null || item.getLocked() != 1)
                .limit(limit)
                .toList();
        if (candidates.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "该天没有可移除的未锁定景点，请先从时间线取消必去点");
        }
        DayRelaxResult result = new DayRelaxResult();
        result.setApplied(confirmed);
        result.setDayIndex(dayIndex);
        result.setItemIds(candidates.stream().map(ItineraryItem::getId).toList());
        Set<Long> poiIds = candidates.stream().map(ItineraryItem::getPoiId)
                .filter(id -> id != null && id > 0).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, String> names = poiIds.isEmpty() ? Map.of()
                : poiMapper.selectBatchIds(poiIds).stream().collect(Collectors.toMap(Poi::getId, Poi::getName));
        for (ItineraryItem item : candidates) {
            result.getPoiNames().add(names.getOrDefault(item.getPoiId(), "未命名景点"));
        }
        if (!confirmed) {
            return result;
        }
        Long startPoiId = items.isEmpty() ? 0L : firstFromPoiId(
                items.stream()
                        .sorted(Comparator.comparing(ItineraryItem::getSeq))
                        .toList());
        String undoJson = undoSnapshot(dayIndex, itinerary, items,
                String.format("移除第 %d 天的 %d 个点位", dayIndex, result.getItemIds().size()));
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.deleteByIds(result.getItemIds());
            List<ItineraryItem> remaining = itineraryItemMapper.selectList(
                    new LambdaQueryWrapper<ItineraryItem>()
                            .eq(ItineraryItem::getItineraryId, itineraryId)
                            .eq(ItineraryItem::getDayIndex, dayIndex)
                            .orderByAsc(ItineraryItem::getSeq));
            int seq = 1;
            for (ItineraryItem item : remaining) {
                if (item.getSeq() == null || item.getSeq() != seq) {
                    itineraryItemMapper.update(null, new LambdaUpdateWrapper<ItineraryItem>()
                            .eq(ItineraryItem::getId, item.getId())
                            .set(ItineraryItem::getSeq, seq));
                    // 同步内存中的序号，避免后续 recalcDay 用旧 seq 回写触发唯一键冲突
                    item.setSeq(seq);
                }
                seq++;
            }
            if (!remaining.isEmpty()) {
                recalcDay(remaining, startPoiId, plannedDayStart(itinerary));
            }
            recalcTotals(itineraryId);
        });
        storeUndo(userId, itineraryId, undoJson);
        return result;
    }

    /** 按新类别估算该站消费：餐饮取人均，风景名胜取门票，其余不计。 */
    private BigDecimal replacementCost(Poi poi, BigDecimal original) {
        BigDecimal value;
        if (CATEGORY_FOOD.equals(poi.getCategoryL1())) {
            value = poi.getAvgCost() != null ? poi.getAvgCost() : nvlDecimal(original);
        } else if (CATEGORY_SIGHT.equals(poi.getCategoryL1())) {
            value = poi.getTicketPrice() == null ? BigDecimal.ZERO : poi.getTicketPrice();
        } else {
            value = BigDecimal.ZERO;
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 重算一天内所有条目的交通与时刻。
     * 排序/删除会改变首条，不能再用首条推算当天起点与出发时刻，因此由调用方显式传入
     * 原始起点与参数快照里的 dayStart；两者都为空时才退回按首条推算。
     */
    private void recalcDay(List<ItineraryItem> items, Long startPoiIdOverride, LocalTime departOverride) {
        ItineraryItem first = items.get(0);
        long startPoiId = startPoiIdOverride == null
                ? (first.getFromPoiId() == null ? 0L : first.getFromPoiId())
                : startPoiIdOverride;
        Set<Long> poiIds = new LinkedHashSet<>();
        for (ItineraryItem item : items) {
            if (item.getPoiId() != null && item.getPoiId() > 0) {
                poiIds.add(item.getPoiId());
            }
        }
        if (startPoiId > 0) {
            poiIds.add(startPoiId);
        }
        Map<Long, Poi> poiMap = poiIds.isEmpty() ? Map.of()
                : poiMapper.selectBatchIds(poiIds).stream()
                .collect(Collectors.toMap(Poi::getId, poi -> poi));
        Poi start = poiMap.get(startPoiId);
        double currentLng = start == null || start.getLng() == null
                ? CITY_CENTER_LNG : start.getLng().doubleValue();
        double currentLat = start == null || start.getLat() == null
                ? CITY_CENTER_LAT : start.getLat().doubleValue();
        // 首条原始出发时刻 = 到达时间 - 交通时间（不能用离开时间，离开时间含停留）
        LocalTime depart;
        if (departOverride != null) {
            depart = departOverride;
        } else if (first.getArriveTime() != null) {
            depart = first.getArriveTime().minusMinutes(nvlZero(first.getTravelMinutes()));
        } else if (first.getLeaveTime() != null) {
            depart = first.getLeaveTime().minusMinutes(
                    nvlZero(first.getStayMinutes()) + nvlZero(first.getTravelMinutes()));
        } else {
            depart = LocalTime.of(9, 0);
        }

        List<ItineraryItem> movable = new ArrayList<>();
        List<AlgoLegsRequest.Leg> queries = new ArrayList<>();
        for (ItineraryItem item : items) {
            Poi poi = poiMap.get(item.getPoiId());
            if (poi == null || poi.getLng() == null || poi.getLat() == null) {
                // POI 被删除时保留该条目原值，不参与本段重算
                continue;
            }
            movable.add(item);
            queries.add(new AlgoLegsRequest.Leg(currentLng, currentLat,
                    poi.getLng().doubleValue(), poi.getLat().doubleValue()));
            currentLng = poi.getLng().doubleValue();
            currentLat = poi.getLat().doubleValue();
        }
        if (queries.isEmpty()) {
            return;
        }
        List<AlgoLegsResponse.Leg> legs = algoClient.legs(new AlgoLegsRequest(queries))
                .map(AlgoLegsResponse::legs)
                .orElseThrow(() -> new BizException(ErrorCode.ITINERARY_ALGO_UNAVAILABLE));
        if (legs == null || legs.size() != movable.size()) {
            throw new BizException(ErrorCode.ITINERARY_ALGO_UNAVAILABLE);
        }

        LocalTime cursor = depart;
        long fromPoiId = startPoiId;
        for (int i = 0; i < movable.size(); i++) {
            ItineraryItem item = movable.get(i);
            AlgoLegsResponse.Leg leg = legs.get(i);
            int minutes = leg.minutes() == null ? 0 : leg.minutes();
            item.setFromPoiId(fromPoiId);
            item.setTravelMinutes(minutes);
            item.setTravelDistanceM(leg.distanceM() == null ? 0 : leg.distanceM());
            item.setTravelCost(decimalOrZero(leg.cost()));
            item.setTravelMode(leg.mode() == null ? "estimate" : leg.mode());
            LocalTime arrive = cursor.plusMinutes(minutes);
            item.setArriveTime(arrive);
            item.setLeaveTime(arrive.plusMinutes(nvlZero(item.getStayMinutes())));
            cursor = item.getLeaveTime();
            fromPoiId = item.getPoiId() == null ? 0L : item.getPoiId();
            itineraryItemMapper.updateById(item);
        }
    }

    /** 主表汇总：花费 = 各站消费 + 各段交通；交通分钟与距离求和。 */
    private void recalcTotals(Long itineraryId) {
        List<ItineraryItem> all = itineraryItemMapper.selectList(
                new LambdaQueryWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId));
        BigDecimal cost = BigDecimal.ZERO;
        int minutes = 0;
        int distance = 0;
        for (ItineraryItem item : all) {
            cost = cost.add(nvlDecimal(item.getCostEstimate()))
                    .add(nvlDecimal(item.getTravelCost()));
            minutes += nvlZero(item.getTravelMinutes());
            distance += nvlZero(item.getTravelDistanceM());
        }
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, itineraryId)
                .set(Itinerary::getTotalCost, cost.setScale(2, RoundingMode.HALF_UP))
                .set(Itinerary::getTotalTravelMinutes, minutes)
                .set(Itinerary::getTotalDistanceM, distance));
    }

    /** 参数快照 mustVisitIds 增删该 POI，保证「重新规划」按最新必去点生成。 */
    private void syncMustVisit(Long itineraryId, String paramsJson, Long poiId, boolean add) {
        if (poiId == null || poiId <= 0) {
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>(parseParams(paramsJson));
        List<Long> ids = new ArrayList<>();
        Object raw = params.get("mustVisitIds");
        if (raw instanceof List<?> list) {
            for (Object value : list) {
                if (value instanceof Number number) {
                    ids.add(number.longValue());
                }
            }
        }
        ids.removeIf(id -> Objects.equals(id, poiId));
        if (add) {
            ids.add(poiId);
        }
        params.put("mustVisitIds", ids);
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, itineraryId)
                .set(Itinerary::getParamsJson, toJson(params)));
    }

    private ItineraryItem requireItem(Long itineraryId, Long itemId) {
        ItineraryItem item = itineraryItemMapper.selectById(itemId);
        if (item == null || !Objects.equals(item.getItineraryId(), itineraryId)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "行程条目不存在");
        }
        return item;
    }

    /** 复制：连同明细一起复制，副本不参与幂等去重、不继承分享 token。 */
    public Long copy(Long userId, Long id) {
        Itinerary source = requireOwned(userId, id);
        Itinerary entity = new Itinerary();
        entity.setUserId(userId);
        entity.setCityAdcode(source.getCityAdcode());
        entity.setTitle(copyTitle(source.getTitle()));
        entity.setStartDate(source.getStartDate());
        entity.setDays(source.getDays());
        entity.setNights(source.getNights());
        entity.setPace(source.getPace());
        entity.setBudgetLevel(source.getBudgetLevel());
        entity.setBudgetAmount(source.getBudgetAmount());
        entity.setCompanion(source.getCompanion());
        entity.setInterests(source.getInterests());
        entity.setParamsJson(source.getParamsJson());
        entity.setTotalCost(source.getTotalCost());
        entity.setTotalTravelMinutes(source.getTotalTravelMinutes());
        entity.setTotalDistanceM(source.getTotalDistanceM());
        entity.setStatus(source.getStatus());
        entity.setAlgoVersion(source.getAlgoVersion());
        entity.setRequestHash(null);

        return transactionTemplate.execute(status -> {
            itineraryMapper.insert(entity);
            List<ItineraryItem> items = itineraryItemMapper.selectList(
                    new LambdaQueryWrapper<ItineraryItem>()
                            .eq(ItineraryItem::getItineraryId, id)
                            .orderByAsc(ItineraryItem::getDayIndex)
                            .orderByAsc(ItineraryItem::getSeq));
            for (ItineraryItem item : items) {
                ItineraryItem row = new ItineraryItem();
                row.setItineraryId(entity.getId());
                row.setDayIndex(item.getDayIndex());
                row.setSeq(item.getSeq());
                row.setPoiId(item.getPoiId());
                row.setItemType(item.getItemType());
                row.setFromPoiId(item.getFromPoiId());
                row.setArriveTime(item.getArriveTime());
                row.setLeaveTime(item.getLeaveTime());
                row.setStayMinutes(item.getStayMinutes());
                row.setTravelMinutes(item.getTravelMinutes());
                row.setTravelDistanceM(item.getTravelDistanceM());
                row.setTravelCost(item.getTravelCost());
                row.setCostEstimate(item.getCostEstimate());
                row.setTravelMode(item.getTravelMode());
                row.setLocked(item.getLocked());
                itineraryItemMapper.insert(row);
            }
            return entity.getId();
        });
    }

    private static String copyTitle(String title) {
        String base = StringUtils.hasText(title) ? title.trim() : "行程";
        String next = base + " 副本";
        return next.length() > 64 ? next.substring(0, 64) : next;
    }

    /** 我的行程：按生成时间倒序分页（只返回摘要，不含明细）。 */
    public PageData<ItineraryListItemVO> list(Long userId, int page, int size) {
        long total = itineraryMapper.selectCount(new LambdaQueryWrapper<Itinerary>()
                .eq(Itinerary::getUserId, userId));
        List<ItineraryListItemVO> rows = List.of();
        if (total > 0) {
            int offset = (page - 1) * size;
            rows = itineraryMapper.selectList(new LambdaQueryWrapper<Itinerary>()
                            .eq(Itinerary::getUserId, userId)
                            .orderByDesc(Itinerary::getCreatedAt)
                            .orderByDesc(Itinerary::getId)
                            .last("LIMIT " + size + " OFFSET " + offset))
                    .stream().map(this::toListItem).toList();
        }
        return new PageData<>(total, page, size, rows);
    }

    /** 行程详情：按天回显条目，联查 poi 补名称与坐标。 */
    public ItineraryDetailVO detail(Long userId, Long id) {
        Itinerary entity = requireOwned(userId, id);
        ItineraryDetailVO vo = new ItineraryDetailVO();
        vo.setId(entity.getId());
        vo.setTitle(entity.getTitle());
        vo.setStartDate(entity.getStartDate());
        vo.setDayCount(entity.getDays());
        vo.setNights(entity.getNights());
        vo.setPace(entity.getPace());
        vo.setBudgetLevel(entity.getBudgetLevel());
        vo.setBudgetAmount(entity.getBudgetAmount());
        vo.setCompanion(entity.getCompanion());
        vo.setInterests(parseInterests(entity.getInterests()));
        vo.setTotalCost(entity.getTotalCost());
        vo.setTotalTravelMinutes(entity.getTotalTravelMinutes());
        vo.setTotalDistanceM(entity.getTotalDistanceM());
        vo.setStatus(entity.getStatus());
        vo.setAlgoVersion(entity.getAlgoVersion());
        vo.setCreatedAt(entity.getCreatedAt());
        vo.setShareToken(entity.getShareToken());
        if (StringUtils.hasText(entity.getShareToken())) {
            vo.setShareUrl(shareBaseUrl + "/" + entity.getShareToken());
        }
        vo.setShareViews(entity.getShareViews() == null ? 0 : entity.getShareViews());
        vo.setShareExpiresAt(entity.getShareExpiresAt());
        vo.setParams(parseParams(entity.getParamsJson()));
        // 付费深度行程：未开通 ITINERARY_GUIDE 时只返回锁定标记，不下发攻略正文
        boolean premium = Integer.valueOf(1).equals(entity.getIsPremium());
        boolean unlocked = !premium || hasGuideEntitlement(userId);
        vo.setPremium(premium);
        vo.setLocked(!unlocked);
        if (unlocked) {
            vo.setGuideContent(entity.getGuideContent());
        }
        vo.setGuideUnlockProductId(premium
                ? productService.findUnlockProductId(GUIDE_ENTITLEMENT_CODE)
                : null);
        vo.setDays(buildDetailDays(entity));
        int undos = undoCount(userId, id);
        vo.setUndoCount(undos);
        vo.setUndoExpiresIn(undos > 0 ? undoExpiresIn(userId, id) : 0);
        vo.setUndoAvailable(undos > 0);
        return vo;
    }

    /** 深度攻略：非付费行程直接返回；付费行程校验 ITINERARY_GUIDE 权益。 */
    public ItineraryGuideVO guide(Long userId, Long id) {
        Itinerary entity = requireOwned(userId, id);
        if (Integer.valueOf(1).equals(entity.getIsPremium()) && !hasGuideEntitlement(userId)) {
            throw new BizException(ErrorCode.GUIDE_LOCKED);
        }
        return new ItineraryGuideVO(entity.getGuideContent());
    }

    /** 分享页攻略：匿名请求没有用户身份，付费行程一律按锁定处理。 */
    public ItineraryGuideVO guideByShareToken(String token) {
        Itinerary entity = findByShareToken(token);
        if (entity == null) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接无效或已取消");
        }
        if (isShareExpired(entity)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接已过期，请联系分享者重新生成");
        }
        if (Integer.valueOf(1).equals(entity.getIsPremium())) {
            throw new BizException(ErrorCode.GUIDE_LOCKED);
        }
        return new ItineraryGuideVO(entity.getGuideContent());
    }

    /** 是否持有有效的行程攻略权益（过期时间可空，空视为长期有效） */
    private boolean hasGuideEntitlement(Long userId) {
        if (userId == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        return userEntitlementMapper.selectCount(new LambdaQueryWrapper<UserEntitlement>()
                .eq(UserEntitlement::getUserId, userId)
                .eq(UserEntitlement::getEntitlementCode, GUIDE_ENTITLEMENT_CODE)
                .eq(UserEntitlement::getStatus, 1)
                .and(w -> w.isNull(UserEntitlement::getExpireAt)
                        .or().gt(UserEntitlement::getExpireAt, now))) > 0;
    }

    /** 行程关联商品：本人可见，按行程内景点汇总在售门票并附带全站套餐。 */
    public ItineraryRelatedProductsVO relatedProducts(Long userId, Long id) {
        Itinerary entity = requireOwned(userId, id);
        return buildRelatedProducts(entity.getId());
    }

    /** 分享页关联商品：凭有效 token 匿名查看，不增加访问计数。 */
    public ItineraryRelatedProductsVO relatedProductsByShareToken(String token) {
        Itinerary entity = findByShareToken(token);
        if (entity == null) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接无效或已取消");
        }
        if (isShareExpired(entity)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接已过期，请联系分享者重新生成");
        }
        return buildRelatedProducts(entity.getId());
    }

    private ItineraryRelatedProductsVO buildRelatedProducts(Long itineraryId) {
        // 按行程顺序去重景点，保证门票分组和用户看到的行程一致
        List<Long> poiIds = itineraryItemMapper.selectList(new LambdaQueryWrapper<ItineraryItem>()
                        .eq(ItineraryItem::getItineraryId, itineraryId)
                        .gt(ItineraryItem::getPoiId, 0)
                        .orderByAsc(ItineraryItem::getDayIndex)
                        .orderByAsc(ItineraryItem::getSeq))
                .stream()
                .map(ItineraryItem::getPoiId)
                .distinct()
                .toList();
        ItineraryRelatedProductsVO vo = new ItineraryRelatedProductsVO();
        vo.setPoiGroups(productService.ticketsByPoiIds(poiIds));
        vo.setPackages(productService.list(1, 6, "PACKAGE", null).getList());
        return vo;
    }

    /** 逐日明细（详情与只读分享共用）：按天数补全，联查 poi 补名称/类别/坐标。 */
    private List<ItineraryDayVO> buildDetailDays(Itinerary entity) {
        List<ItineraryItemVO> items = itineraryItemMapper.selectDetailItems(entity.getId());
        for (ItineraryItemVO item : items) {
            // DB 用 locked 表示用户指定，对外统一为 mustVisit，与生成接口命名一致
            item.setMustVisit(item.getLocked() != null && item.getLocked() == 1);
        }
        Map<Integer, List<ItineraryItemVO>> grouped = items.stream()
                .collect(Collectors.groupingBy(
                        item -> item.getDayIndex() == null ? 1 : item.getDayIndex(),
                        LinkedHashMap::new, Collectors.toList()));

        List<ItineraryDayVO> days = new ArrayList<>();
        // 按天数补全，避免"某天没有条目"时前端少一个日期标签
        for (int d = 1; d <= entity.getDays(); d++) {
            List<ItineraryItemVO> dayItems = grouped.getOrDefault(d, List.of());
            ItineraryDayVO day = new ItineraryDayVO();
            day.setDayIndex(d);
            day.setDate(entity.getStartDate().plusDays(d - 1L));
            day.setItems(dayItems);
            day.setTravelMinutes(dayItems.stream()
                    .mapToInt(item -> nvlZero(item.getTravelMinutes())).sum());
            day.setDistanceM(dayItems.stream()
                    .mapToInt(item -> nvlZero(item.getTravelDistanceM())).sum());
            day.setCost(dayItems.stream()
                    .map(item -> nvlDecimal(item.getCostEstimate())
                            .add(nvlDecimal(item.getTravelCost())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP));
            days.add(day);
        }
        return days;
    }

    /**
     * 生成分享 token（未分享则新建，已过期则换新 token 并重置有效期）；
     * 有效期内的重复调用原样返回，保证幂等。只允许本人操作。
     */
    public ShareVO share(Long userId, Long id) {
        Itinerary entity = requireOwned(userId, id);
        // 精确到秒，避免前端解析带纳秒的时间字符串时出现兼容问题
        LocalDateTime now = LocalDateTime.now().withNano(0);
        String token = entity.getShareToken();
        LocalDateTime expiresAt = entity.getShareExpiresAt();
        if (!StringUtils.hasText(token) || isShareExpired(entity)) {
            String generated = UUID.randomUUID().toString().replace("-", "");
            LocalDateTime nextExpiry = now.plusDays(Math.max(1, shareTtlDays));
            // 条件更新：并发下只有一个请求能写入，避免生成两个 token
            int updated = itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                    .eq(Itinerary::getId, id)
                    .and(w -> w.isNull(Itinerary::getShareToken)
                            .or()
                            .isNull(Itinerary::getShareExpiresAt)
                            .or()
                            .lt(Itinerary::getShareExpiresAt, now))
                    .set(Itinerary::getShareToken, generated)
                    .set(Itinerary::getShareExpiresAt, nextExpiry));
            if (updated > 0) {
                token = generated;
                expiresAt = nextExpiry;
            } else {
                Itinerary latest = itineraryMapper.selectById(id);
                token = latest.getShareToken();
                expiresAt = latest.getShareExpiresAt();
            }
        }
        return new ShareVO(token, shareBaseUrl + "/" + token, expiresAt);
    }

    /** 取消分享：token 与有效期一并置空，旧链接立即失效。 */
    public void revokeShare(Long userId, Long id) {
        requireOwned(userId, id);
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, id)
                .set(Itinerary::getShareToken, null)
                .set(Itinerary::getShareExpiresAt, null));
    }

    /** 只读分享：凭 token 读取，不暴露画像、参数快照与用户标识。 */
    public SharedItineraryVO shared(String token) {
        Itinerary entity = findByShareToken(token);
        if (entity == null) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接无效或已取消");
        }
        if (isShareExpired(entity)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接已过期，请联系分享者重新生成");
        }
        // 计数放在原子 UPDATE 里，避免并发读改写丢失
        itineraryMapper.update(null, new LambdaUpdateWrapper<Itinerary>()
                .eq(Itinerary::getId, entity.getId())
                .setSql("share_views = share_views + 1"));
        return toShared(entity);
    }

    /** PDF 下载复用同一份只读视图，但不重复计一次访问（分享页已计过）。 */
    public SharedItineraryVO sharedForPdf(String token) {
        Itinerary entity = findByShareToken(token);
        if (entity == null) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接无效或已取消");
        }
        if (isShareExpired(entity)) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND, "分享链接已过期，请联系分享者重新生成");
        }
        return toShared(entity);
    }

    private SharedItineraryVO toShared(Itinerary entity) {
        SharedItineraryVO vo = new SharedItineraryVO();
        vo.setTitle(entity.getTitle());
        vo.setStartDate(entity.getStartDate());
        vo.setDayCount(entity.getDays());
        vo.setNights(entity.getNights());
        vo.setTotalCost(entity.getTotalCost());
        vo.setTotalTravelMinutes(entity.getTotalTravelMinutes());
        vo.setTotalDistanceM(entity.getTotalDistanceM());
        vo.setStatus(entity.getStatus());
        vo.setCreatedAt(entity.getCreatedAt());
        vo.setDays(buildDetailDays(entity));
        return vo;
    }

    /**
     * 分享入口页元信息：只读一次主表 + 首站封面，不增加访问计数，
     * 供聊天工具抓取 OG 标签时使用（抓取不应算作一次真实访问）。
     */
    public ShareMetaVO shareMeta(String token) {
        Itinerary entity = findByShareToken(token);
        ShareMetaVO vo = new ShareMetaVO();
        vo.setShareUrl(shareBaseUrl + "/" + (token == null ? "" : token));
        if (entity == null || isShareExpired(entity)) {
            vo.setTitle("分享的行程");
            vo.setDescription("链接可能已过期，或分享已被取消。");
            return vo;
        }
        vo.setTitle(entity.getTitle());
        StringBuilder desc = new StringBuilder();
        if (entity.getStartDate() != null) {
            desc.append(entity.getStartDate()).append(" 起 · ");
        }
        desc.append(entity.getDays()).append(" 天 ").append(entity.getNights()).append(" 晚");
        if (entity.getTotalCost() != null) {
            desc.append(" · 预估花费 ¥")
                    .append(entity.getTotalCost().setScale(0, RoundingMode.HALF_UP));
        }
        vo.setDescription(desc.toString());
        vo.setImageUrl(firstCoverUrl(entity.getId()));
        return vo;
    }

    /** 分享是否已过期；历史数据没有过期时间时视为长期有效 */
    private boolean isShareExpired(Itinerary entity) {
        return entity.getShareExpiresAt() != null
                && entity.getShareExpiresAt().isBefore(LocalDateTime.now());
    }

    private Itinerary findByShareToken(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        return itineraryMapper.selectOne(new LambdaQueryWrapper<Itinerary>()
                .eq(Itinerary::getShareToken, token));
    }

    /** 首站（跳过住宿条目）封面，用作 OG 图片；无图返回 null。 */
    private String firstCoverUrl(Long itineraryId) {
        ItineraryItem item = itineraryItemMapper.selectOne(new LambdaQueryWrapper<ItineraryItem>()
                .eq(ItineraryItem::getItineraryId, itineraryId)
                .gt(ItineraryItem::getPoiId, 0)
                .ne(ItineraryItem::getItemType, "lodging")
                .orderByAsc(ItineraryItem::getDayIndex)
                .orderByAsc(ItineraryItem::getSeq)
                .last("LIMIT 1"));
        if (item == null) {
            return null;
        }
        PoiPhoto photo = poiPhotoMapper.selectOne(new LambdaQueryWrapper<PoiPhoto>()
                .eq(PoiPhoto::getPoiId, item.getPoiId())
                .orderByAsc(PoiPhoto::getSeq)
                .last("LIMIT 1"));
        if (photo == null || !StringUtils.hasText(photo.getUrl())) {
            return null;
        }
        String url = photo.getUrl();
        return url.startsWith("http://") ? "https://" + url.substring(7) : url;
    }

    /**
     * 归一化按晚酒店：长度补齐到晚数，null 表示自动选择。
     * 兼容旧版 single lodgingPoiId（等价于每晚固定同一家）。
     */
    /** 按天必去点：长度不超过天数、每天最多 3 个、ID 为正且不跨天重复。 */
    private List<List<Long>> normalizeMustVisitByDay(List<List<Long>> source, int days) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        if (source.size() > days) {
            throw new BizException(ErrorCode.INVALID_PARAM, "按天必去点天数不能超过游玩天数");
        }
        List<List<Long>> result = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (int i = 0; i < source.size(); i++) {
            List<Long> ids = source.get(i) == null ? List.of() : source.get(i);
            if (ids.size() > 3) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "第 " + (i + 1) + " 天最多指定 3 个必去点");
            }
            List<Long> normalized = new ArrayList<>();
            for (Long id : ids) {
                if (id == null || id <= 0) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "必去点 ID 必须为正整数");
                }
                if (!seen.add(id)) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "同一个必去点不能指定到多天");
                }
                normalized.add(id);
            }
            result.add(normalized);
        }
        return result;
    }

    private List<Long> normalizeLodgingIds(List<Long> ids, Long legacyId, int nights) {
        if (nights <= 0) {
            if ((ids != null && !ids.isEmpty()) || legacyId != null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "没有住宿晚数，不能指定酒店");
            }
            return List.of();
        }
        List<Long> source = new ArrayList<>();
        if (ids != null && !ids.isEmpty()) {
            source.addAll(ids);
        } else if (legacyId != null) {
            for (int i = 0; i < nights; i++) {
                source.add(legacyId);
            }
        } else {
            return List.of();
        }
        if (source.size() > nights) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "指定酒店晚数不能超过 " + nights + " 晚");
        }
        while (source.size() < nights) {
            source.add(null);
        }
        for (int i = 0; i < source.size(); i++) {
            Long id = source.get(i);
            if (id != null && id <= 0) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "第 " + (i + 1) + " 晚酒店 ID 必须为正整数");
            }
        }
        Set<Long> unique = source.stream().filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!unique.isEmpty()) {
            Map<Long, Poi> found = poiMapper.selectBatchIds(unique).stream()
                    .collect(Collectors.toMap(Poi::getId, poi -> poi));
            for (int i = 0; i < source.size(); i++) {
                Long id = source.get(i);
                if (id == null) {
                    continue;
                }
                Poi poi = found.get(id);
                if (poi == null || !Integer.valueOf(1).equals(poi.getStatus())
                        || !"住宿服务".equals(poi.getCategoryL1())) {
                    throw new BizException(ErrorCode.INVALID_PARAM,
                            "第 " + (i + 1) + " 晚酒店不存在、已下架或不是住宿类 POI");
                }
            }
        }
        return source;
    }

    /**
     * 请求指纹：把实际生效参数规范化后取 SHA-256 前 32 位。
     * 相同参数（含画像回落结果）得到相同指纹，用于生成中的互斥锁。
     * 标题不参与计算，避免用户仅改名就影响并发判定。
     */
    private String fingerprint(Long userId, int days, int nights, String pace, String budgetLevel,
                               BigDecimal budgetAmount, BigDecimal dailyBudget,
                               Map<String, Double> interests, String companion,
                               LocalDate startDate, double lng, double lat,
                               String lodgingPreference, List<Long> mustVisitIds,
                               List<List<Long>> mustVisitByDay,
                               List<Long> lodgingPoiIds, boolean useAlns,
                               List<String> preferredTags, List<String> avoidTags, boolean strictTagFilter) {
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("userId", userId);
        material.put("days", days);
        material.put("nights", nights);
        material.put("pace", pace);
        material.put("budgetLevel", budgetLevel);
        material.put("budgetAmount", budgetAmount == null ? null : budgetAmount.toPlainString());
        material.put("dailyBudget", dailyBudget == null ? null : dailyBudget.toPlainString());
        material.put("interests", interests.keySet().stream().sorted().toList());
        material.put("companion", companion);
        material.put("startDate", startDate.toString());
        material.put("start", String.format("%.4f,%.4f", lng, lat));
        material.put("lodgingPreference", lodgingPreference);
        material.put("mustVisitIds", mustVisitIds.stream().sorted().toList());
        material.put("mustVisitByDay", mustVisitByDay);
        material.put("lodgingPoiIds", lodgingPoiIds);
        material.put("useAlns", useAlns);
        material.put("preferredTags", preferredTags);
        material.put("avoidTags", avoidTags);
        material.put("strictTagFilter", strictTagFilter);
        return sha256Hex(toJson(material)).substring(0, 32);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** Redis SETNX 去重锁；Redis 异常时降级为无锁（DB 去重仍兜底）。 */
    private boolean acquirePlanLock(String key) {
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForValue()
                    .setIfAbsent(key, "1", Duration.ofSeconds(lockTtlSeconds)));
        } catch (Exception e) {
            log.warn("行程生成锁不可用，降级为无锁执行：{}", e.getMessage());
            return true;
        }
    }

    private void releasePlanLock(String key) {
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            log.warn("行程生成锁释放失败（将随 TTL 过期）：{}", e.getMessage());
        }
    }

    /** 删除行程：先删明细再删主表，同一事务。 */
    public void delete(Long userId, Long id) {
        requireOwned(userId, id);
        transactionTemplate.executeWithoutResult(status -> {
            itineraryItemMapper.delete(new LambdaQueryWrapper<ItineraryItem>()
                    .eq(ItineraryItem::getItineraryId, id));
            itineraryMapper.deleteById(id);
        });
    }

    /** 归属校验：不存在 404；存在但不属于当前用户 403（不返回他人行程内容）。 */
    private Itinerary requireOwned(Long userId, Long id) {
        Itinerary entity = itineraryMapper.selectById(id);
        if (entity == null) {
            throw new BizException(ErrorCode.ITINERARY_NOT_FOUND);
        }
        if (!Objects.equals(entity.getUserId(), userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问他人行程");
        }
        return entity;
    }

    private ItineraryListItemVO toListItem(Itinerary entity) {
        ItineraryListItemVO vo = new ItineraryListItemVO();
        vo.setId(entity.getId());
        vo.setTitle(entity.getTitle());
        vo.setStartDate(entity.getStartDate());
        vo.setDays(entity.getDays());
        vo.setNights(entity.getNights());
        vo.setStatus(entity.getStatus());
        vo.setTotalCost(entity.getTotalCost());
        vo.setTotalTravelMinutes(entity.getTotalTravelMinutes());
        vo.setTotalDistanceM(entity.getTotalDistanceM());
        vo.setAlgoVersion(entity.getAlgoVersion());
        vo.setCreatedAt(entity.getCreatedAt());
        return vo;
    }

    private List<String> parseInterests(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JsonProcessingException e) {
            log.warn("行程兴趣快照解析失败，已忽略：{}", e.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> parseParams(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            log.warn("行程参数快照解析失败，已忽略：{}", e.getMessage());
            return Map.of();
        }
    }

    /** 主表 + 明细一次写入；明细按 days 顺序逐条 insert（单次 20~40 行，无需批量优化）。 */
    private Long persist(Itinerary itinerary, List<PlanDay> days) {
        itineraryMapper.insert(itinerary);
        Long itineraryId = itinerary.getId();
        for (int d = 0; d < days.size(); d++) {
            PlanDay day = days.get(d);
            List<PlanItem> items = day.getItems() == null ? List.of() : day.getItems();
            int dayIndex = day.getDayIndex() == null ? d + 1 : day.getDayIndex();
            for (int i = 0; i < items.size(); i++) {
                PlanItem item = items.get(i);
                ItineraryItem row = new ItineraryItem();
                row.setItineraryId(itineraryId);
                row.setDayIndex(dayIndex);
                row.setSeq(item.getSeq() == null ? i + 1 : item.getSeq());
                row.setPoiId(item.getPoiId());
                row.setItemType(item.getItemType() == null ? "visit" : item.getItemType());
                row.setFromPoiId(item.getFromPoiId() == null ? 0L : item.getFromPoiId());
                row.setArriveTime(parseTime(item.getArriveTime()));
                row.setLeaveTime(parseTime(item.getLeaveTime()));
                row.setStayMinutes(nvlZero(item.getStayMinutes()));
                row.setTravelMinutes(nvlZero(item.getTravelMinutes()));
                row.setTravelDistanceM(nvlZero(item.getTravelDistanceM()));
                row.setTravelCost(decimalOrZero(item.getTravelCost()));
                row.setCostEstimate(decimalOrZero(item.getCostEstimate()));
                row.setTravelMode(item.getTravelMode() == null ? "estimate" : item.getTravelMode());
                // 必去点映射为锁定：后续行程编辑/重算时保留（TD-47 → F-08）
                row.setLocked(Boolean.TRUE.equals(item.getMustVisit()) ? 1 : 0);
                itineraryItemMapper.insert(row);
            }
        }
        return itineraryId;
    }

    private ItineraryVO buildVO(Long id, Itinerary entity, AlgoPlanResponse response) {
        ItineraryVO vo = new ItineraryVO();
        vo.setId(id);
        vo.setTitle(entity.getTitle());
        vo.setAlgoVersion(response.modelVersion());
        vo.setRequestId(response.requestId());
        vo.setLatencyMs(response.latencyMs() == null ? 0 : response.latencyMs());
        vo.setReused(false);
        vo.setSummary(response.summary());
        vo.setDays(response.days());
        vo.setParams(response.params());
        vo.setAlns(response.alns());
        return vo;
    }

    /**
     * 兴趣装配：请求传了类别则视为「本次临时覆盖」（权重统一 1.0），否则读问卷画像。
     * 返回 LinkedHashMap 以保留顺序（画像按权重降序，覆盖按用户输入顺序）。
     */
    private Map<String, Double> resolveInterests(Long userId, List<String> override) {
        Map<String, Double> interests = new LinkedHashMap<>();
        if (override != null && !override.isEmpty()) {
            for (String category : override) {
                if (StringUtils.hasText(category)) {
                    interests.put(category.trim(), 1.0);
                }
            }
            return interests;
        }
        userInterestMapper.selectList(new LambdaQueryWrapper<UserInterest>()
                        .eq(UserInterest::getUserId, userId)
                        .gt(UserInterest::getWeight, BigDecimal.ZERO)
                        .orderByDesc(UserInterest::getWeight))
                .forEach(row -> interests.put(row.getCategory(), row.getWeight().doubleValue()));
        return interests;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            // 快照序列化失败属于数据完整性问题，直接失败比写入残缺行程更安全
            throw new BizException(ErrorCode.SERVER_ERROR, "行程参数快照序列化失败");
        }
    }

    private static String firstNonBlank(String first, String second, String fallback) {
        if (StringUtils.hasText(first)) {
            return first;
        }
        return StringUtils.hasText(second) ? second : fallback;
    }

    private static Double doubleOrNull(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private static Integer nvlZero(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal nvlDecimal(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal decimalOrZero(Double value) {
        return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private static LocalTime parseTime(String hhmm) {
        return StringUtils.hasText(hhmm) ? LocalTime.parse(hhmm) : null;
    }
}
