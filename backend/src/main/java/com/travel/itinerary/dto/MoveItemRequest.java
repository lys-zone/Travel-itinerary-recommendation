package com.travel.itinerary.dto;

import lombok.Data;

/** 跨天移动点位请求 */
@Data
public class MoveItemRequest {

    /** 目标天序号，从 1 开始 */
    private Integer targetDayIndex;
}
