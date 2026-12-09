package com.travel.mq;

/**
 * 帖子索引同步事件：action = UPSERT / DELETE。
 */
public record PostSyncMessage(Long postId, String action) {

    public static final String ACTION_UPSERT = "UPSERT";
    public static final String ACTION_DELETE = "DELETE";

    public boolean isDelete() {
        return ACTION_DELETE.equals(action);
    }
}
