package com.travel.itinerary.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 行程列表项（"我的行程"分页展示，不含明细）。
 */
@Data
public class ItineraryListItemVO {

    private Long id;
    private String title;
    private LocalDate startDate;
    private Integer days;
    private Integer nights;
    /** generated=可行 / draft=存在未满足约束 */
    private String status;
    private BigDecimal totalCost;
    private Integer totalTravelMinutes;
    private Integer totalDistanceM;
    private String algoVersion;
    private LocalDateTime createdAt;
}
