package com.travel.mq;

import com.travel.config.MqProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 社区派生数据事件入口：帖子索引、计数刷库、评论通知。
 * 返回 false 表示 MQ 不可用，由业务方回落本地同步处理。
 */
@Component
@RequiredArgsConstructor
public class CommunityEventPublisher {

    private static final String TYPE_POST_SYNC = "post.sync";
    private static final String TYPE_COUNTER_FLUSH = "counter.flush";
    private static final String TYPE_COMMENT_NOTIFY = "notify.comment";

    private final MqPublisher mqPublisher;
    private final MqProperties properties;

    public boolean publishPostSync(Long postId, boolean delete) {
        String action = delete ? PostSyncMessage.ACTION_DELETE : PostSyncMessage.ACTION_UPSERT;
        return mqPublisher.publish(properties.getQueues().getPostSync(),
                MqMessage.of(TYPE_POST_SYNC, new PostSyncMessage(postId, action)));
    }

    public boolean publishCounterFlush(Long postId, int likeDelta, int commentDelta) {
        return mqPublisher.publish(properties.getQueues().getCounterFlush(),
                MqMessage.of(TYPE_COUNTER_FLUSH, new CounterFlushMessage(postId, likeDelta, commentDelta)));
    }

    public boolean publishCommentNotify(CommentNotifyMessage message) {
        return mqPublisher.publish(properties.getQueues().getNotifyComment(),
                MqMessage.of(TYPE_COMMENT_NOTIFY, message));
    }
}
