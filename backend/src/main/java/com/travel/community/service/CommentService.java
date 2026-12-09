package com.travel.community.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.community.dto.CommentCreateRequest;
import com.travel.community.dto.CommentVO;
import com.travel.community.entity.CommentInfo;
import com.travel.community.entity.Post;
import com.travel.community.mapper.CommentInfoMapper;
import com.travel.community.mapper.PostMapper;
import com.travel.mq.CommentNotifyMessage;
import com.travel.mq.CommunityEventPublisher;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import com.travel.user.entity.User;
import com.travel.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 帖子 / POI 统一评论。
 * <p>
 * 一级评论分页返回，回复跟随便一级评论一次性返回（只支持两级），
 * 避免前端再为每条评论单独请求回复；作者昵称/头像批量回查。
 * 删除为软删除；评论数同步增减，异步化留给 V3-11 统一处理计数。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommentService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_COMMENT_LENGTH = 1000;
    private static final String COMMENT_COUNT_KEY = "post:comment:";
    private static final int NOTIFY_CONTENT_LENGTH = 50;

    private final CommentInfoMapper commentInfoMapper;
    private final PostMapper postMapper;
    private final PoiMapper poiMapper;
    private final UserMapper userMapper;
    private final StringRedisTemplate redisTemplate;
    private final CommunityEventPublisher communityEventPublisher;
    private final NotificationService notificationService;

    public PageData<CommentVO> listForPost(Long postId, int page, int size) {
        requirePost(postId);
        return list(CommentInfo.TARGET_POST, postId, page, size);
    }

    public PageData<CommentVO> listForPoi(Long poiId, int page, int size) {
        requirePoi(poiId);
        return list(CommentInfo.TARGET_POI, poiId, page, size);
    }

    @Transactional
    public Long createForPost(Long postId, CommentCreateRequest request, Long userId) {
        requirePost(postId);
        return create(CommentInfo.TARGET_POST, postId, request, userId);
    }

    @Transactional
    public Long createForPoi(Long poiId, CommentCreateRequest request, Long userId) {
        requirePoi(poiId);
        return create(CommentInfo.TARGET_POI, poiId, request, userId);
    }

    /**
     * 删除权限：评论作者本人；帖子评论额外允许帖子作者删除自己帖子下的评论；
     * POI 评论只允许评论作者删除（管理端后续再补）。
     */
    @Transactional
    public void delete(Long id, Long userId) {
        CommentInfo comment = commentInfoMapper.selectById(id);
        if (comment == null || Integer.valueOf(1).equals(comment.getDeleted())) {
            throw new BizException(ErrorCode.COMMENT_NOT_FOUND, "评论不存在或已删除");
        }
        boolean author = Objects.equals(comment.getUserId(), userId);
        boolean postOwner = false;
        if (!author && CommentInfo.TARGET_POST.equals(comment.getTargetType())) {
            Post post = postMapper.selectById(comment.getTargetId());
            postOwner = post != null && Objects.equals(post.getUserId(), userId);
        }
        if (!author && !postOwner) {
            throw new BizException(ErrorCode.COMMENT_FORBIDDEN, "无权删除该评论");
        }
        commentInfoMapper.update(null, new LambdaUpdateWrapper<CommentInfo>()
                .eq(CommentInfo::getId, id)
                .set(CommentInfo::getDeleted, 1));
        runAfterCommit(() -> adjustCommentCount(comment.getTargetType(), comment.getTargetId(), -1));
    }

    private PageData<CommentVO> list(String targetType, Long targetId, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        long total = commentInfoMapper.selectCount(topLevelQuery(targetType, targetId));
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        List<CommentInfo> tops = commentInfoMapper.selectList(topLevelQuery(targetType, targetId)
                .orderByAsc(CommentInfo::getCreatedAt)
                .orderByAsc(CommentInfo::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize));
        if (tops.isEmpty()) {
            return new PageData<>(total, safePage, safeSize, List.of());
        }

        List<Long> topIds = tops.stream().map(CommentInfo::getId).toList();
        List<CommentInfo> replies = commentInfoMapper.selectList(new LambdaQueryWrapper<CommentInfo>()
                .eq(CommentInfo::getTargetType, targetType)
                .eq(CommentInfo::getTargetId, targetId)
                .in(CommentInfo::getParentId, topIds)
                .eq(CommentInfo::getStatus, 1)
                .eq(CommentInfo::getDeleted, 0)
                .orderByAsc(CommentInfo::getCreatedAt)
                .orderByAsc(CommentInfo::getId));

        Map<Long, User> authors = loadAuthors(tops, replies);
        Map<Long, List<CommentInfo>> replyMap = new LinkedHashMap<>();
        for (CommentInfo reply : replies) {
            replyMap.computeIfAbsent(reply.getParentId(), k -> new ArrayList<>()).add(reply);
        }

        List<CommentVO> items = tops.stream().map(top -> {
            CommentVO vo = toVO(top, authors);
            vo.setReplies(replyMap.getOrDefault(top.getId(), List.of()).stream()
                    .map(reply -> toVO(reply, authors)).toList());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, items);
    }

    private Long create(String targetType, Long targetId, CommentCreateRequest request, Long userId) {
        String content = request.getContent().trim();
        if (content.length() > MAX_COMMENT_LENGTH) {
            throw new BizException(ErrorCode.CONTENT_INVALID, "评论不能超过 1000 字");
        }

        long parentId = 0L;
        Long replyToUserId = request.getReplyToUserId();
        CommentInfo parent = null;
        if (request.getParentId() != null && request.getParentId() > 0) {
            parent = commentInfoMapper.selectById(request.getParentId());
            if (parent == null
                    || !targetType.equals(parent.getTargetType())
                    || !targetId.equals(parent.getTargetId())
                    || Integer.valueOf(1).equals(parent.getDeleted())
                    || !Integer.valueOf(1).equals(parent.getStatus())) {
                throw new BizException(ErrorCode.COMMENT_NOT_FOUND, "回复的评论不存在或已删除");
            }
            // 只保留两级：回复二级评论时归一到它的一级评论（parent_id 是 bigint，必须按 Long 比较）
            parentId = (parent.getParentId() != null && parent.getParentId() > 0)
                    ? parent.getParentId()
                    : parent.getId();
            if (replyToUserId == null) {
                replyToUserId = parent.getUserId();
            }
        }

        CommentInfo comment = new CommentInfo();
        comment.setTargetType(targetType);
        comment.setTargetId(targetId);
        comment.setUserId(userId);
        comment.setParentId(parentId);
        comment.setReplyToUserId(replyToUserId);
        comment.setContent(content);
        comment.setLikeCount(0);
        comment.setStatus(1);
        comment.setDeleted(0);
        commentInfoMapper.insert(comment);

        Long commentId = comment.getId();
        String notifyContent = buildNotifyContent(targetType, parent, userId, content);
        Long receiverId = resolveReceiverId(targetType, targetId, parent);
        runAfterCommit(() -> {
            adjustCommentCount(targetType, targetId, 1);
            if (receiverId != null && !receiverId.equals(userId)) {
                CommentNotifyMessage message = new CommentNotifyMessage(
                        commentId, targetId, receiverId, userId, notifyContent);
                if (!communityEventPublisher.publishCommentNotify(message)) {
                    notificationService.save(commentId, receiverId, userId, notifyContent);
                }
            }
        });
        return commentId;
    }

    /** 计数：先更新 Redis，再投递 counter.flush 异步刷库；MQ 不可用时同步落库 */
    private void adjustCommentCount(String targetType, Long targetId, int delta) {
        // poi 表没有 comment_count 字段，POI 评论数按需实时统计
        if (!CommentInfo.TARGET_POST.equals(targetType)) {
            return;
        }
        bumpCommentCache(targetId, delta);
        if (!communityEventPublisher.publishCounterFlush(targetId, 0, delta)) {
            postMapper.adjustCommentCount(targetId, delta);
        }
    }

    private void bumpCommentCache(Long postId, int delta) {
        String key = COMMENT_COUNT_KEY + postId;
        try {
            if (Boolean.TRUE.equals(redisTemplate.hasKey(key))) {
                Long value = redisTemplate.opsForValue().increment(key, delta);
                if (value != null && value < 0) {
                    redisTemplate.opsForValue().set(key, "0");
                }
            } else {
                Post post = postMapper.selectById(postId);
                int base = post == null || post.getCommentCount() == null ? 0 : post.getCommentCount();
                redisTemplate.opsForValue().set(key, String.valueOf(Math.max(base + delta, 0)));
            }
        } catch (Exception e) {
            log.debug("评论计数缓存更新失败，忽略：postId={}, error={}", postId, e.getMessage());
        }
    }

    /** 通知接收人：回复通知父评论作者，一级评论通知帖子作者，POI 评论不通知 */
    private Long resolveReceiverId(String targetType, Long targetId, CommentInfo parent) {
        if (!CommentInfo.TARGET_POST.equals(targetType)) {
            return null;
        }
        if (parent != null) {
            return parent.getUserId();
        }
        Post post = postMapper.selectById(targetId);
        return post == null ? null : post.getUserId();
    }

    private String buildNotifyContent(String targetType, CommentInfo parent, Long actorId, String content) {
        if (!CommentInfo.TARGET_POST.equals(targetType)) {
            return null;
        }
        User actor = userMapper.selectById(actorId);
        String nickname = actor == null || actor.getNickname() == null ? "有人" : actor.getNickname();
        String action = parent != null ? "回复了你的评论" : "评论了你的帖子";
        String snippet = content.length() <= NOTIFY_CONTENT_LENGTH
                ? content : content.substring(0, NOTIFY_CONTENT_LENGTH) + "...";
        return nickname + action + "：" + snippet;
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

    private LambdaQueryWrapper<CommentInfo> topLevelQuery(String targetType, Long targetId) {
        return new LambdaQueryWrapper<CommentInfo>()
                .eq(CommentInfo::getTargetType, targetType)
                .eq(CommentInfo::getTargetId, targetId)
                .eq(CommentInfo::getParentId, 0L)
                .eq(CommentInfo::getStatus, 1)
                .eq(CommentInfo::getDeleted, 0);
    }

    private CommentVO toVO(CommentInfo comment, Map<Long, User> authors) {
        CommentVO vo = new CommentVO();
        vo.setId(comment.getId());
        vo.setUserId(comment.getUserId());
        User author = authors.get(comment.getUserId());
        vo.setNickname(author == null ? null : author.getNickname());
        vo.setAvatar(author == null ? null : author.getAvatar());
        vo.setParentId(comment.getParentId());
        vo.setReplyToUserId(comment.getReplyToUserId());
        User replyTo = comment.getReplyToUserId() == null ? null : authors.get(comment.getReplyToUserId());
        vo.setReplyToNickname(replyTo == null ? null : replyTo.getNickname());
        vo.setContent(comment.getContent());
        vo.setLikeCount(comment.getLikeCount());
        vo.setCreatedAt(comment.getCreatedAt());
        return vo;
    }

    private Map<Long, User> loadAuthors(List<CommentInfo> tops, List<CommentInfo> replies) {
        Set<Long> userIds = new java.util.LinkedHashSet<>();
        tops.forEach(comment -> {
            if (comment.getUserId() != null) {
                userIds.add(comment.getUserId());
            }
            if (comment.getReplyToUserId() != null) {
                userIds.add(comment.getReplyToUserId());
            }
        });
        replies.forEach(comment -> {
            if (comment.getUserId() != null) {
                userIds.add(comment.getUserId());
            }
            if (comment.getReplyToUserId() != null) {
                userIds.add(comment.getReplyToUserId());
            }
        });
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, user -> user));
    }

    private void requirePost(Long postId) {
        Post post = postMapper.selectById(postId);
        if (post == null || !Integer.valueOf(0).equals(post.getDeleted())
                || !Integer.valueOf(1).equals(post.getStatus())) {
            throw new BizException(ErrorCode.POST_NOT_FOUND, "帖子不存在或已删除");
        }
    }

    private void requirePoi(Long poiId) {
        Poi poi = poiMapper.selectById(poiId);
        if (poi == null || !Integer.valueOf(1).equals(poi.getStatus())) {
            throw new BizException(ErrorCode.POI_NOT_FOUND, "POI 不存在");
        }
    }
}
