package com.travel.poi.dto;

import lombok.Data;

/**
 * 当前登录用户对某个 POI 的个人状态。
 * 与公共详情分离，避免用户态数据被写进共享缓存导致串用户。
 */
@Data
public class PoiUserStateVO {

    private Long poiId;

    /** 是否已收藏 */
    private boolean favorited;

    /** 我的评分（1-5），未评分为 null */
    private Integer myScore;
}
