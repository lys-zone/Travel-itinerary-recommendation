package com.travel.itinerary.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 行程详情（含逐日明细、画像快照与生成参数快照）。
 */
@Data
public class ItineraryDetailVO {

    private Long id;
    private String title;
    private LocalDate startDate;
    /** 游玩天数（与 days 列表长度一致） */
    private Integer dayCount;
    private Integer nights;
    private String pace;
    private String budgetLevel;
    private BigDecimal budgetAmount;
    private String companion;
    /** 兴趣类别快照 */
    private List<String> interests;
    private BigDecimal totalCost;
    private Integer totalTravelMinutes;
    private Integer totalDistanceM;
    private String status;
    private String algoVersion;
    private LocalDateTime createdAt;
    /** 当前分享 token；未分享为 null。仅行程所有者可见，供详情页展示/取消分享 */
    private String shareToken;
    /** 只读分享页地址；未分享为 null */
    private String shareUrl;
    /** 分享页累计访问次数，供所有者查看 */
    private Integer shareViews;
    /** 分享链接过期时间；未分享或历史数据为 null */
    private LocalDateTime shareExpiresAt;
    /** 生成参数快照（算法实际生效值） */
    private Map<String, Object> params;
    /** 是否付费深度行程 */
    private Boolean premium;
    /** 深度攻略是否锁定（premium 且未开通权益） */
    private Boolean locked;
    /** 深度攻略正文；locked=true 时不返回 */
    private String guideContent;
    /** 解锁商品 ID（按权益编码匹配在售 UNLOCK 商品），无则 null */
    private Long guideUnlockProductId;
    /** 逐日明细（与 /plan 返回的 days 结构一致） */
    private List<ItineraryDayVO> days;
    /** 10 分钟内是否还有可撤销的编辑，供页面刷新后恢复撤销入口 */
    private Boolean undoAvailable;
    /** 可撤销步数（最多 8 步） */
    private Integer undoCount;
    /** 撤销记录剩余有效秒数，供前端倒计时提示 */
    private Integer undoExpiresIn;
}
