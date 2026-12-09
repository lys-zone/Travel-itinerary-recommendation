package com.travel.itinerary.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 只读分享视图：只暴露行程本身，不含画像、参数快照与用户标识。
 */
@Data
public class SharedItineraryVO {

    private String title;
    private LocalDate startDate;
    private Integer dayCount;
    private Integer nights;
    private BigDecimal totalCost;
    private Integer totalTravelMinutes;
    private Integer totalDistanceM;
    /** generated=可行 / draft=存在未满足约束 */
    private String status;
    private LocalDateTime createdAt;
    private List<ItineraryDayVO> days;
}
