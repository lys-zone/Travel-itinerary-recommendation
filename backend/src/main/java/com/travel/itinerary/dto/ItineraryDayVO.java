package com.travel.itinerary.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 行程中的一天（日期与当天汇总由后端补算，明细来自 itinerary_item）。
 */
@Data
public class ItineraryDayVO {

    private Integer dayIndex;
    private LocalDate date;
    private List<ItineraryItemVO> items;
    private Integer travelMinutes;
    private Integer distanceM;
    private BigDecimal cost;
}
