package com.travel.itinerary.dto;

import lombok.Data;

/** 追加一天请求：默认同时增加一晚住宿 */
@Data
public class AddDayRequest {

    /** false=只加一天不加住宿；默认 true */
    private Boolean withLodging;

    /** 在第几天之后插入；空或等于当前天数表示追加到末尾 */
    private Integer afterDayIndex;

    /** 指定新一晚的酒店 POI；为空则沿用相邻那晚的酒店 */
    private Long lodgingPoiId;
}
