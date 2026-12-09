package com.travel.itinerary.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 行程主表：一次生成 = 一条记录，保存生成时的画像快照。
 * <p>
 * 行程是静态结果，用户之后修改问卷不会改变历史行程（TD-33 只写本表，不回写 user_profile）。
 */
@Data
@TableName("itinerary")
public class Itinerary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String cityAdcode;
    private String title;
    private LocalDate startDate;
    private Integer days;
    private Integer nights;
    /** 画像快照：relaxed/moderate/packed */
    private String pace;
    /** 画像快照：low/medium/high */
    private String budgetLevel;
    /** 自定义总预算，非空时优先于 budgetLevel */
    private BigDecimal budgetAmount;
    /** 画像快照：solo/couple/family/friends */
    private String companion;
    /** 兴趣一级类别快照，JSON 数组字符串 */
    private String interests;
    /** 生成参数快照（含 must_visit_ids / lodging_preference / daily_budget 等），JSON 字符串 */
    private String paramsJson;
    private BigDecimal totalCost;
    private Integer totalTravelMinutes;
    private Integer totalDistanceM;
    /** generated=可行 / draft=已生成但存在未满足的约束 */
    private String status;
    /** 1=付费深度行程，攻略需要购买 ITINERARY_GUIDE 权益 */
    private Integer isPremium;
    /** 深度攻略正文；未解锁时详情接口不返回 */
    private String guideContent;
    /** 算法版本，如 plan-alns-v1 */
    private String algoVersion;
    /** 生成请求指纹：用于生成中的并发互斥，相同参数不会同时重算（TD-51） */
    private String requestHash;
    /** 只读分享 token，未分享为 null */
    private String shareToken;
    /** 分享页累计访问次数（只读页每次加载 +1） */
    private Integer shareViews;
    /** 分享链接过期时间；未分享为 null，过期后凭 token 访问返回 404 */
    private LocalDateTime shareExpiresAt;
    /** 生成时间（DB 默认值写入，插入时不赋值） */
    private LocalDateTime createdAt;
}
