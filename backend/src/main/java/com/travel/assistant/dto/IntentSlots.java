package com.travel.assistant.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 与 ItineraryPlanRequest 对齐的规划槽位 */
@Data
public class IntentSlots {

    private Integer days;
    private Integer nights;
    private String pace;
    private String budgetLevel;
    private BigDecimal budgetAmount;
    private String companion;
    private List<String> interests = new ArrayList<>();
    private List<String> preferredTags = new ArrayList<>();
    private String lodgingPreference;
    private BigDecimal startLng;
    private BigDecimal startLat;
    private LocalDate startDate;

    /** 出行结束日期，由开始日期 + 天数推导，仅用于回显 */
    private LocalDate endDate;

    /** 原始相对日期描述（如「下周末」「周六」），用于回显，不参与排程 */
    private String dateHint;

    /** 出发城市（如「上海」）；只做记录与提示，不改变杭州覆盖范围 */
    private String departureCity;

    /** 预算口径：total=总预算 / per_person=人均 */
    private String budgetScope;

    /** 想避开的景点标签，仅取标签白名单；由算法做硬约束 */
    private List<String> avoidTags = new ArrayList<>();

    /** 同行人细分：儿童年龄 */
    private Integer childAge;

    /**
     * 软约束代码：no_hiking / crowd_free / indoor_first / noon_rest /
     * photo_spot / quiet_lodging / elderly / toddler。
     * 有数据支撑的落到参数，没有数据支撑的一律写入 warnings。
     */
    private List<String> constraints = new ArrayList<>();

    private List<Long> mustVisitIds = new ArrayList<>();
}
