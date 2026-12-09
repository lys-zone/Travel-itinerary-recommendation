package com.travel.community.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.PageData;
import com.travel.community.dto.NotificationVO;
import com.travel.community.entity.Notification;
import com.travel.community.mapper.NotificationMapper;
import com.travel.user.entity.User;
import com.travel.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 站内通知读写。
 * <p>
 * 写入按 (user_id, target_type=COMMENT, target_id=commentId) 去重，
 * 同一评论重复消费或重投不会产生重复通知；通知内容在消息里已组装好。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_CONTENT_LENGTH = 255;

    private final NotificationMapper notificationMapper;
    private final UserMapper userMapper;

    public void save(Long commentId, Long receiverId, Long actorId, String content) {
        if (commentId == null || receiverId == null || Objects.equals(receiverId, actorId)) {
            return;
        }
        long exists = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, receiverId)
                .eq(Notification::getTargetType, "COMMENT")
                .eq(Notification::getTargetId, commentId));
        if (exists > 0) {
            return;
        }
        Notification notification = new Notification();
        notification.setUserId(receiverId);
        notification.setType(Notification.TYPE_COMMENT);
        notification.setTargetType("COMMENT");
        notification.setTargetId(commentId);
        notification.setActorId(actorId);
        notification.setContent(truncate(content));
        notification.setReadFlag(0);
        notificationMapper.insert(notification);
    }

    /**
     * 通用通知写入：按接收人 + 类型 + 关联对象去重，供支付/退款事件重复消费时幂等使用。
     */
    public void saveOnce(Long userId, String type, String targetType, Long targetId, String content) {
        if (userId == null || type == null || targetType == null || targetId == null) {
            return;
        }
        long exists = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getType, type)
                .eq(Notification::getTargetType, targetType)
                .eq(Notification::getTargetId, targetId));
        if (exists > 0) {
            return;
        }
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setType(type);
        notification.setTargetType(targetType);
        notification.setTargetId(targetId);
        notification.setContent(truncate(content));
        notification.setReadFlag(0);
        notificationMapper.insert(notification);
    }

    public PageData<NotificationVO> list(Long userId, int page, int size, boolean unreadOnly) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        long total = notificationMapper.selectCount(baseQuery(userId, unreadOnly));
        if (total == 0) {
            return new PageData<>(0, safePage, safeSize, List.of());
        }
        List<Notification> rows = notificationMapper.selectList(baseQuery(userId, unreadOnly)
                .orderByDesc(Notification::getCreatedAt)
                .orderByDesc(Notification::getId)
                .last("LIMIT " + safeSize + " OFFSET " + (long) (safePage - 1) * safeSize));
        Map<Long, User> actors = loadActors(rows);
        List<NotificationVO> items = rows.stream().map(row -> {
            NotificationVO vo = new NotificationVO();
            vo.setId(row.getId());
            vo.setType(row.getType());
            vo.setTargetType(row.getTargetType());
            vo.setTargetId(row.getTargetId());
            vo.setActorId(row.getActorId());
            User actor = row.getActorId() == null ? null : actors.get(row.getActorId());
            vo.setActorNickname(actor == null ? null : actor.getNickname());
            vo.setActorAvatar(actor == null ? null : actor.getAvatar());
            vo.setContent(row.getContent());
            vo.setReadFlag(row.getReadFlag());
            vo.setCreatedAt(row.getCreatedAt());
            return vo;
        }).toList();
        return new PageData<>(total, safePage, safeSize, items);
    }

    public long unreadCount(Long userId) {
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0));
    }

    public void markRead(Long id, Long userId) {
        int updated = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, id)
                .eq(Notification::getUserId, userId)
                .set(Notification::getReadFlag, 1));
        if (updated == 0) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND, "通知不存在");
        }
    }

    public void markAllRead(Long userId) {
        notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0)
                .set(Notification::getReadFlag, 1));
    }

    private LambdaQueryWrapper<Notification> baseQuery(Long userId, boolean unreadOnly) {
        LambdaQueryWrapper<Notification> query = new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId);
        if (unreadOnly) {
            query.eq(Notification::getReadFlag, 0);
        }
        return query;
    }

    private Map<Long, User> loadActors(List<Notification> rows) {
        List<Long> actorIds = rows.stream().map(Notification::getActorId)
                .filter(Objects::nonNull).distinct().toList();
        if (actorIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return userMapper.selectBatchIds(actorIds).stream()
                .collect(Collectors.toMap(User::getId, user -> user));
    }

    private static String truncate(String content) {
        if (content == null) {
            return null;
        }
        return content.length() <= MAX_CONTENT_LENGTH
                ? content : content.substring(0, MAX_CONTENT_LENGTH);
    }
}
