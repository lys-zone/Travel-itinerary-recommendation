package com.travel.mq;

/**
 * 计数刷库事件：把 Redis 上的点赞/评论增量异步刷回 post 表。
 * 幂等由信封 eventId 在消费端去重。
 */
public record CounterFlushMessage(Long postId, int likeDelta, int commentDelta) {
}
