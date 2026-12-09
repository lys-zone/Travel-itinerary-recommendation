package com.travel.itinerary.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 「某天太赶」的移除预览或执行结果，只涉及指定当天的未锁定景点。 */
@Data
public class DayRelaxResult {

    private boolean applied;
    private Integer dayIndex;
    private List<Long> itemIds = new ArrayList<>();
    private List<String> poiNames = new ArrayList<>();
}
