package com.travel.mq;

/**
 * 评论通知事件：消费者写入 notification 表。
 * 内容在生产者侧组装好，避免消费者再回查昵称。
 */
public record CommentNotifyMessage(Long commentId, Long postId, Long receiverId,
                                   Long actorId, String content) {
}
