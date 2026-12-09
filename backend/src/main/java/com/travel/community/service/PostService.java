package com.travel.community.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.community.dto.LikeStateVO;
import com.travel.community.dto.PoiBriefVO;
import com.travel.community.dto.PostDetailVO;
import com.travel.community.dto.PostSaveRequest;
import com.travel.community.dto.PostSummaryVO;
import com.travel.community.entity.Post;
import com.travel.community.entity.PostImage;
import com.travel.community.entity.PostLike;
import com.travel.community.entity.PostPoi;
import com.travel.community.mapper.PostImageMapper;
import com.travel.community.mapper.PostLikeMapper;
import com.travel.community.mapper.PostMapper;
import com.travel.community.mapper.PostPoiMapper;
import com.travel.mq.CommunityEventPublisher;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import com.travel.search.EsQueryExecutor;
import com.travel.search.PostIndexSyncService;
import com.travel.search.PostSearchService;
import com.travel.trade.order.entity.OrderInfo;
import com.travel.trade.order.entity.OrderItem;
import com.travel.trade.order.mapper.OrderInfoMapper;
import com.travel.trade.order.mapper.OrderItemMapper;
import com.travel.user.entity.User;
import com.travel.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 社区帖子读写。
 * <p>
 * 列表用批量补充作者、关联 POI 的方式组装，避免逐帖回查（N+1）；
 * 编辑/删除只允许作者本人，删除为软删除，数据库记录保留。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final String SORT_HOT = "hot";
    /** 点赞计数缓存：Redis 先更新，MySQL 由 counter.flush 异步刷回 */
    private static final String LIKE_COUNT_KEY = "post:like:";
    private static final String COMMENT_COUNT_KEY = "post:comment:";

    private final PostMapper postMapper;
    private final PostImageMapper postImageMapper;
    private final PostPoiMapper postPoiMapper;
    private final PostLikeMapper postLikeMapper;
    private final UserMapper userMapper;
    private final PoiMapper poiMapper;
    private final StringRedisTemplate redisTemplate;
    private final EsQueryExecutor esQueryExecutor;
    private final PostSearchService postSearchService;
    private final PostIndexSyncService postIndexSyncService;
    private final CommunityEventPublisher communityEventPublisher;
    private final OrderInfoMapper orderInfoMapper;
    private final OrderItemMapper orderItemMapper;

    public PageData<PostSummaryVO> list(int page, int size, String sort, String keyword, Long poiId) {
        if (StringUtils.hasText(keyword)) {
            int safePage = Math.max(page, 1);
            int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
            // 关键词检索优先走 ES，异常/超时/关闭时回落 MySQL LIKE
            PageData<PostSummaryVO> result = esQueryExecutor.execute("帖子搜索",
                    () -> postSearchService.searchOnEs(keyword.trim(), sort, poiId, safePage, safeSize),
                    () -> listFromMysql(page, size, sort, keyword, poiId));
            // ES 文档不含交易字段，按 id 批量补齐已购标记
            fillVerified(result.getList());
            return result;
        }
        return listFromMysql(page, size, sort, null, poiId);
    }

    /** POI 详情页的「相关游记」：复用列表逻辑，按 POI 过滤 */
    public PageData<PostSummaryVO> listByPoi(Long poiId, int page, int size) {
        Poi poi = poiMapper.selectById(poiId);
        if (poi == null || !Integer.valueOf(1).equals(poi.getStatus())) {
            throw new BizException(ErrorCode.POI_NOT_FOUND, "POI 不存在");
        }
        return listFromMysql(page, size, "latest", null, poiId);
    }

    private PageData<PostSummaryVO> listFromMysql(int page, int size, String sort,
                                                  String keyword, Long poiId) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        List<Long> poiFilterIds = null;
        if (poiId != null) {
            poiFilterIds = postPoiMapper.selectList(new LambdaQueryWrapper<PostPoi>()
                            .eq(PostPoi::getPoiId, poiId)
                            .select(PostPoi::getPostId))
                    .stream().map(PostPoi::getPostId).distinct().toList();
            if (poiFilterIds.isEmpty()) {
                return new PageData<>(0, safePage, safeSize, List.of());
            }
        }

        long total = postMapper.selectCount(baseQuery(keyword, poiFilterIds));
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }

        LambdaQueryWrapper<Post> pageQuery = baseQuery(keyword, poiFilterIds);
        if (SORT_HOT.equals(sort)) {
            pageQuery.orderByDesc(Post::getLikeCount).orderByDesc(Post::getViewCount)
                    .orderByDesc(Post::getCreatedAt);
        } else {
            pageQuery.orderByDesc(Post::getCreatedAt);
        }
        pageQuery.orderByDesc(Post::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize);
        List<Post> posts = postMapper.selectList(pageQuery);
        if (posts.isEmpty()) {
            return new PageData<>(total, safePage, safeSize, List.of());
        }

        Map<Long, User> authors = loadAuthors(posts);
        Map<Long, List<String>> poiNames = loadPoiNames(posts.stream().map(Post::getId).toList());
        Map<Long, Integer> likeCounts = loadLikeCounts(posts);
        Map<Long, Integer> commentCounts = loadCommentCounts(posts);

        List<PostSummaryVO> items = posts.stream().map(post -> {
            PostSummaryVO vo = new PostSummaryVO();
            vo.setId(post.getId());
            vo.setUserId(post.getUserId());
            User author = authors.get(post.getUserId());
            vo.setAuthorNickname(author == null ? null : author.getNickname());
            vo.setAuthorAvatar(author == null ? null : author.getAvatar());
            vo.setTitle(post.getTitle());
            vo.setCoverUrl(post.getCoverUrl());
            vo.setLikeCount(likeCounts.getOrDefault(post.getId(), 0));
            vo.setCommentCount(commentCounts.getOrDefault(post.getId(), 0));
            vo.setViewCount(post.getViewCount());
            vo.setCreatedAt(post.getCreatedAt());
            vo.setPoiNames(poiNames.getOrDefault(post.getId(), List.of()));
            vo.setVerifiedPurchase(Integer.valueOf(1).equals(post.getVerifiedPurchase()));
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, items);
    }

    public PostDetailVO detail(Long id, Long userId) {
        Post post = requireVisiblePost(id);
        postMapper.incrementViewCount(id);

        PostDetailVO vo = new PostDetailVO();
        vo.setId(post.getId());
        vo.setUserId(post.getUserId());
        User author = userMapper.selectById(post.getUserId());
        vo.setAuthorNickname(author == null ? null : author.getNickname());
        vo.setAuthorAvatar(author == null ? null : author.getAvatar());
        vo.setTitle(post.getTitle());
        vo.setContent(post.getContent());
        vo.setCoverUrl(post.getCoverUrl());
        vo.setLikeCount(readLikeCount(post));
        vo.setCommentCount(readCommentCount(post));
        vo.setViewCount(post.getViewCount() == null ? 1 : post.getViewCount() + 1);
        vo.setCreatedAt(post.getCreatedAt());
        vo.setUpdatedAt(post.getUpdatedAt());
        vo.setImageUrls(postImageMapper.selectList(new LambdaQueryWrapper<PostImage>()
                        .eq(PostImage::getPostId, id)
                        .orderByAsc(PostImage::getSeq))
                .stream().map(PostImage::getUrl).toList());
        vo.setPois(loadPoiBriefs(id));
        vo.setVerifiedPurchase(Integer.valueOf(1).equals(post.getVerifiedPurchase()));
        vo.setLiked(userId != null && postLikeMapper.selectCount(new LambdaQueryWrapper<PostLike>()
                .eq(PostLike::getPostId, id)
                .eq(PostLike::getUserId, userId)) > 0);
        return vo;
    }

    @Transactional
    public Long create(PostSaveRequest request, Long userId) {
        List<String> imageUrls = normalizeImages(request.getImageUrls());
        List<Long> poiIds = normalizePoiIds(request.getPoiIds());
        validatePois(poiIds);

        Post post = new Post();
        post.setUserId(userId);
        post.setTitle(request.getTitle().trim());
        post.setContent(request.getContent().trim());
        post.setCoverUrl(imageUrls.isEmpty() ? null : imageUrls.get(0));
        post.setStatus(1);
        post.setLikeCount(0);
        post.setCommentCount(0);
        post.setViewCount(0);
        post.setDeleted(0);
        applyVerifiedPurchase(post, request.getOrderId(), userId, poiIds);
        postMapper.insert(post);

        saveImages(post.getId(), imageUrls);
        savePois(post.getId(), poiIds);
        syncIndexAfterCommit(post.getId(), false);
        return post.getId();
    }

    @Transactional
    public void update(Long id, PostSaveRequest request, Long userId) {
        Post post = requireOwnedPost(id, userId);
        List<String> imageUrls = normalizeImages(request.getImageUrls());
        List<Long> poiIds = normalizePoiIds(request.getPoiIds());
        validatePois(poiIds);

        postMapper.update(null, new LambdaUpdateWrapper<Post>()
                .eq(Post::getId, post.getId())
                .set(Post::getTitle, request.getTitle().trim())
                .set(Post::getContent, request.getContent().trim())
                .set(Post::getCoverUrl, imageUrls.isEmpty() ? null : imageUrls.get(0)));

        postImageMapper.delete(new LambdaQueryWrapper<PostImage>().eq(PostImage::getPostId, id));
        saveImages(id, imageUrls);
        postPoiMapper.delete(new LambdaQueryWrapper<PostPoi>().eq(PostPoi::getPostId, id));
        savePois(id, poiIds);
        if (request.getOrderId() != null) {
            Post probe = new Post();
            applyVerifiedPurchase(probe, request.getOrderId(), userId, poiIds);
            postMapper.update(null, new LambdaUpdateWrapper<Post>()
                    .eq(Post::getId, id)
                    .set(Post::getOrderId, probe.getOrderId())
                    .set(Post::getVerifiedPurchase, probe.getVerifiedPurchase()));
        }
        syncIndexAfterCommit(id, false);
    }

    /** ES 结果补齐已购标记：按 id 批量回查，避免逐帖查询 */
    private void fillVerified(List<PostSummaryVO> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Map<Long, Integer> flags = postMapper.selectBatchIds(items.stream()
                        .map(PostSummaryVO::getId).toList())
                .stream()
                .collect(Collectors.toMap(Post::getId,
                        post -> post.getVerifiedPurchase() == null ? 0 : post.getVerifiedPurchase()));
        items.forEach(vo -> vo.setVerifiedPurchase(
                Integer.valueOf(1).equals(flags.get(vo.getId()))));
    }

    /**
     * 晒单订单校验：必须是本人已完成订单，且帖子关联 POI 至少命中一个订单明细景点。
     * 不传 orderId 时按普通帖子处理，不限制发帖。
     */
    private void applyVerifiedPurchase(Post post, Long orderId, Long userId, List<Long> poiIds) {
        post.setOrderId(null);
        post.setVerifiedPurchase(0);
        if (orderId == null) {
            return;
        }
        OrderInfo order = orderInfoMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getUserId(), userId)) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND, "订单不存在");
        }
        if (!"COMPLETED".equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "仅已完成的订单可用于晒单");
        }
        if (poiIds.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "晒单需至少关联一个订单中的景点");
        }
        Set<Long> orderPoiIds = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId))
                .stream()
                .map(OrderItem::getPoiId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (poiIds.stream().noneMatch(orderPoiIds::contains)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "关联景点与订单商品不匹配");
        }
        post.setOrderId(orderId);
        post.setVerifiedPurchase(1);
    }

    /** 软删除：列表与详情按 deleted=0 过滤，数据保留可恢复 */
    public void delete(Long id, Long userId) {
        Post post = requireOwnedPost(id, userId);
        postMapper.update(null, new LambdaUpdateWrapper<Post>()
                .eq(Post::getId, post.getId())
                .set(Post::getDeleted, 1));
        syncIndexAfterCommit(post.getId(), true);
    }

    /**
     * 事务提交后投递 post.sync；MQ 不可用时回落直连 ES（异步，失败只记日志）。
     */
    private void syncIndexAfterCommit(Long postId, boolean delete) {
        Runnable task = () -> {
            boolean published = communityEventPublisher.publishPostSync(postId, delete);
            if (!published) {
                if (delete) {
                    postIndexSyncService.deleteAsync(postId);
                } else {
                    postIndexSyncService.syncOneAsync(postId);
                }
            }
        };
        runAfterCommit(task);
    }

    private void runAfterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** 点赞，幂等：已点赞时直接返回当前状态，不重复计数 */
    @Transactional
    public LikeStateVO like(Long postId, Long userId) {
        requireVisiblePost(postId);
        int inserted = postLikeMapper.insertIgnore(postId, userId);
        if (inserted > 0) {
            changeLikeCount(postId, 1);
        }
        return new LikeStateVO(true, currentLikeCount(postId));
    }

    /** 取消点赞，幂等：未点赞时直接返回当前状态 */
    @Transactional
    public LikeStateVO unlike(Long postId, Long userId) {
        requireVisiblePost(postId);
        int deleted = postLikeMapper.delete(new LambdaQueryWrapper<PostLike>()
                .eq(PostLike::getPostId, postId)
                .eq(PostLike::getUserId, userId));
        if (deleted > 0) {
            changeLikeCount(postId, -1);
        }
        return new LikeStateVO(false, currentLikeCount(postId));
    }

    /**
     * 点赞计数：先更新 Redis，再投递 counter.flush 异步刷库；
     * MQ 不可用时同步落库，保证计数不丢。
     */
    private void changeLikeCount(Long postId, int delta) {
        bumpCountCache(LIKE_COUNT_KEY, postId, delta, true);
        runAfterCommit(() -> {
            if (!communityEventPublisher.publishCounterFlush(postId, delta, 0)) {
                postMapper.adjustLikeCount(postId, delta);
            }
        });
    }

    private int currentLikeCount(Long postId) {
        Integer cached = readCachedCount(LIKE_COUNT_KEY, postId);
        if (cached != null) {
            return cached;
        }
        Post post = postMapper.selectById(postId);
        int count = post == null || post.getLikeCount() == null ? 0 : post.getLikeCount();
        writeCount(LIKE_COUNT_KEY, postId, count);
        return count;
    }

    private int readLikeCount(Post post) {
        Integer cached = readCachedCount(LIKE_COUNT_KEY, post.getId());
        if (cached != null) {
            return cached;
        }
        int count = post.getLikeCount() == null ? 0 : post.getLikeCount();
        writeCount(LIKE_COUNT_KEY, post.getId(), count);
        return count;
    }

    private int readCommentCount(Post post) {
        Integer cached = readCachedCount(COMMENT_COUNT_KEY, post.getId());
        if (cached != null) {
            return cached;
        }
        int count = post.getCommentCount() == null ? 0 : post.getCommentCount();
        writeCount(COMMENT_COUNT_KEY, post.getId(), count);
        return count;
    }

    private Map<Long, Integer> loadLikeCounts(List<Post> posts) {
        return loadCounts(LIKE_COUNT_KEY, posts, true);
    }

    private Map<Long, Integer> loadCommentCounts(List<Post> posts) {
        return loadCounts(COMMENT_COUNT_KEY, posts, false);
    }

    /** 批量读取计数：缓存缺失的用数据库值回填 */
    private Map<Long, Integer> loadCounts(String prefix, List<Post> posts, boolean like) {
        Map<Long, Integer> result = new HashMap<>(posts.size());
        List<String> keys = posts.stream().map(post -> prefix + post.getId()).toList();
        List<String> cached = null;
        try {
            cached = redisTemplate.opsForValue().multiGet(keys);
        } catch (Exception e) {
            log.debug("计数批量读取失败，全部回落数据库：{}", e.getMessage());
        }
        for (int i = 0; i < posts.size(); i++) {
            Post post = posts.get(i);
            String value = cached == null ? null : cached.get(i);
            if (value != null) {
                try {
                    result.put(post.getId(), Integer.parseInt(value));
                    continue;
                } catch (NumberFormatException ignored) {
                    // 非法缓存值按未命中处理
                }
            }
            int dbValue = like
                    ? (post.getLikeCount() == null ? 0 : post.getLikeCount())
                    : (post.getCommentCount() == null ? 0 : post.getCommentCount());
            result.put(post.getId(), dbValue);
            writeCount(prefix, post.getId(), dbValue);
        }
        return result;
    }

    /** Redis 计数增量；key 缺失时用数据库值初始化，避免 INCR 从 0 开始丢基数 */
    private void bumpCountCache(String prefix, Long postId, int delta, boolean like) {
        String key = prefix + postId;
        try {
            if (Boolean.TRUE.equals(redisTemplate.hasKey(key))) {
                Long value = redisTemplate.opsForValue().increment(key, delta);
                if (value != null && value < 0) {
                    redisTemplate.opsForValue().set(key, "0");
                }
            } else {
                Post post = postMapper.selectById(postId);
                int base = post == null ? 0
                        : (like ? (post.getLikeCount() == null ? 0 : post.getLikeCount())
                        : (post.getCommentCount() == null ? 0 : post.getCommentCount()));
                redisTemplate.opsForValue().set(key, String.valueOf(Math.max(base + delta, 0)));
            }
        } catch (Exception e) {
            log.debug("计数缓存更新失败，忽略：postId={}, error={}", postId, e.getMessage());
        }
    }

    private Integer readCachedCount(String prefix, Long postId) {
        try {
            String cached = redisTemplate.opsForValue().get(prefix + postId);
            return cached == null ? null : Integer.parseInt(cached);
        } catch (Exception e) {
            log.debug("计数缓存读取失败，回落数据库：postId={}, error={}", postId, e.getMessage());
            return null;
        }
    }

    private void writeCount(String prefix, Long postId, int count) {
        try {
            redisTemplate.opsForValue().set(prefix + postId, String.valueOf(count));
        } catch (Exception e) {
            log.debug("计数缓存写入失败，忽略：postId={}, error={}", postId, e.getMessage());
        }
    }

    private LambdaQueryWrapper<Post> baseQuery(String keyword, List<Long> poiFilterIds) {
        LambdaQueryWrapper<Post> query = new LambdaQueryWrapper<Post>()
                .eq(Post::getStatus, 1)
                .eq(Post::getDeleted, 0);
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            query.and(w -> w.like(Post::getTitle, kw).or().like(Post::getContent, kw));
        }
        if (poiFilterIds != null) {
            query.in(Post::getId, poiFilterIds);
        }
        return query;
    }

    private Post requireVisiblePost(Long id) {
        Post post = postMapper.selectById(id);
        if (post == null || !Integer.valueOf(0).equals(post.getDeleted())
                || !Integer.valueOf(1).equals(post.getStatus())) {
            throw new BizException(ErrorCode.POST_NOT_FOUND, "帖子不存在或已删除");
        }
        return post;
    }

    private Post requireOwnedPost(Long id, Long userId) {
        Post post = requireVisiblePost(id);
        if (!Objects.equals(post.getUserId(), userId)) {
            throw new BizException(ErrorCode.POST_FORBIDDEN, "只能操作自己的帖子");
        }
        return post;
    }

    private Map<Long, User> loadAuthors(List<Post> posts) {
        List<Long> userIds = posts.stream().map(Post::getUserId)
                .filter(Objects::nonNull).distinct().toList();
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, user -> user));
    }

    /** 一次查出本页帖子的 POI 关联与 POI 名称，避免逐帖查询 */
    private Map<Long, List<String>> loadPoiNames(List<Long> postIds) {
        if (postIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<PostPoi> links = postPoiMapper.selectList(new LambdaQueryWrapper<PostPoi>()
                .in(PostPoi::getPostId, postIds));
        if (links.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, Poi> poiMap = loadPoiMap(links.stream().map(PostPoi::getPoiId).collect(Collectors.toSet()));
        Map<Long, List<String>> result = new LinkedHashMap<>();
        for (PostPoi link : links) {
            Poi poi = poiMap.get(link.getPoiId());
            if (poi != null) {
                result.computeIfAbsent(link.getPostId(), k -> new ArrayList<>()).add(poi.getName());
            }
        }
        return result;
    }

    private List<PoiBriefVO> loadPoiBriefs(Long postId) {
        List<Long> poiIds = postPoiMapper.selectList(new LambdaQueryWrapper<PostPoi>()
                        .eq(PostPoi::getPostId, postId))
                .stream().map(PostPoi::getPoiId).toList();
        if (poiIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Poi> poiMap = loadPoiMap(new LinkedHashSet<>(poiIds));
        return poiIds.stream()
                .map(poiMap::get)
                .filter(Objects::nonNull)
                .map(poi -> new PoiBriefVO(poi.getId(), poi.getName(), poi.getCategoryL1()))
                .toList();
    }

    private Map<Long, Poi> loadPoiMap(Set<Long> poiIds) {
        if (poiIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return poiMapper.selectBatchIds(poiIds).stream()
                .collect(Collectors.toMap(Poi::getId, poi -> poi));
    }

    private void validatePois(List<Long> poiIds) {
        if (poiIds.isEmpty()) {
            return;
        }
        Map<Long, Poi> poiMap = loadPoiMap(new LinkedHashSet<>(poiIds));
        boolean allValid = poiIds.stream().allMatch(poiId -> {
            Poi poi = poiMap.get(poiId);
            return poi != null && Integer.valueOf(1).equals(poi.getStatus());
        });
        if (!allValid) {
            throw new BizException(ErrorCode.CONTENT_INVALID, "关联的 POI 不存在或已下架");
        }
    }

    private void saveImages(Long postId, List<String> imageUrls) {
        for (int i = 0; i < imageUrls.size(); i++) {
            PostImage image = new PostImage();
            image.setPostId(postId);
            image.setSeq(i);
            image.setUrl(imageUrls.get(i));
            postImageMapper.insert(image);
        }
    }

    private void savePois(Long postId, List<Long> poiIds) {
        for (Long poiId : poiIds) {
            PostPoi link = new PostPoi();
            link.setPostId(postId);
            link.setPoiId(poiId);
            postPoiMapper.insert(link);
        }
    }

    /** 去空、去重并保持传入顺序；图片顺序即展示顺序 */
    private static List<String> normalizeImages(List<String> imageUrls) {
        if (imageUrls == null || imageUrls.isEmpty()) {
            return List.of();
        }
        return imageUrls.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static List<Long> normalizePoiIds(List<Long> poiIds) {
        if (poiIds == null || poiIds.isEmpty()) {
            return List.of();
        }
        return poiIds.stream().filter(Objects::nonNull).distinct().toList();
    }
}
