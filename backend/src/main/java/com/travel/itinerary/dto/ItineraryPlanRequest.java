package com.travel.itinerary.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 行程生成请求（前端向导页）。
 * <p>
 * 画像字段（pace / budgetLevel / companion / interests）为<b>本次请求的临时覆盖</b>（TD-33）：
 * 传空则回落到 user_profile 快照，不回写用户画像。
 */
@Data
public class ItineraryPlanRequest {

    @NotNull(message = "游玩天数不能为空")
    @Min(value = 1, message = "游玩天数至少为 1")
    @Max(value = 15, message = "游玩天数最多为 15")
    private Integer days;

    /** 住宿晚数，不传则按 days-1；允许「3 天 4 夜」这类组合 */
    @Min(value = 0, message = "住宿晚数不能为负")
    @Max(value = 15, message = "住宿晚数最多为 15")
    private Integer nights;

    @Pattern(regexp = "relaxed|moderate|packed", message = "节奏只能是 relaxed/moderate/packed")
    private String pace;

    @Pattern(regexp = "low|medium|high", message = "预算档位只能是 low/medium/high")
    private String budgetLevel;

    @DecimalMin(value = "0", message = "总预算不能为负")
    @DecimalMax(value = "100000", message = "总预算过大")
    private BigDecimal budgetAmount;

    @DecimalMin(value = "0", message = "日预算不能为负")
    @DecimalMax(value = "20000", message = "日预算过大")
    private BigDecimal dailyBudget;

    @Pattern(regexp = "solo|couple|family|friends", message = "同行人只能是 solo/couple/family/friends")
    private String companion;

    /** 兴趣类别覆盖，如 ["风景名胜","餐饮服务"]；传空则使用问卷画像 */
    @Size(max = 5, message = "兴趣类别最多 5 个")
    private List<String> interests;

    /** 标签级偏好，仅影响景点召回；未知标签由服务层过滤 */
    @Size(max = 7, message = "偏好标签最多 7 个")
    private List<String> preferredTags;

    /** 想避开的景点标签（硬约束），取值与 preferredTags 相同；无匹配候选时算法会放开并提示 */
    @Size(max = 7, message = "避开标签最多 7 个")
    private List<String> avoidTags;

    /** true=景点类硬过滤；无匹配候选时算法自动放开并写入提示 */
    private Boolean strictTagFilter;

    @DecimalMin(value = "-180", message = "经度范围 -180 ~ 180")
    @DecimalMax(value = "180", message = "经度范围 -180 ~ 180")
    private BigDecimal startLng;

    @DecimalMin(value = "-90", message = "纬度范围 -90 ~ 90")
    @DecimalMax(value = "90", message = "纬度范围 -90 ~ 90")
    private BigDecimal startLat;

    private LocalDate startDate;

    /** 用户指定的必去点位，硬约束：排不下会在响应 summary.unmetMustVisit 中报告 */
    @Size(max = 20, message = "必去点最多 20 个")
    private List<Long> mustVisitIds;

    /**
     * 按天指定的必去点：下标 0 = 第 1 天，每天最多 3 个。
     * 指定后必去点会锁定在对应那天，不再跨天挪动。
     */
    @Size(max = 15, message = "按天必去点最多 15 天")
    private List<List<Long>> mustVisitByDay;

    /**
     * 按晚指定的酒店：下标 0 = 第 1 晚，null 表示该晚由算法自动选择。
     * 长度不超过住宿晚数，未传的尾部晚数按自动处理。
     */
    @Size(max = 15, message = "指定酒店最多 15 晚")
    private List<Long> lodgingPoiIds;

    /** 旧版单酒店参数：等价于每晚都固定使用这家酒店（新前端不再发送） */
    private Long lodgingPoiId;

    @Pattern(regexp = "reuse|cheap|auto", message = "住宿偏好只能是 reuse/cheap/auto")
    private String lodgingPreference;

    /** 是否使用 ALNS 优化（默认 true；求解 2~5 秒） */
    private Boolean useAlns;

    /** true=只预览不落库，返回 previewId，确认后再保存 */
    private Boolean preview;

    @Size(max = 64, message = "标题最多 64 个字符")
    private String title;
}
