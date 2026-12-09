package com.travel.itinerary.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 行程条目：一天内按 seq 排序，住宿挂在当天末尾（itemType=lodging）。
 */
@Data
@TableName("itinerary_item")
public class ItineraryItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long itineraryId;
    /** 第几天，从 1 开始 */
    private Integer dayIndex;
    /** 当天顺序，从 1 开始 */
    private Integer seq;
    /** 站点 POI，0 表示城市中心虚拟起点 */
    private Long poiId;
    /** visit / meal / lodging */
    private String itemType;
    /** 上一站 POI，0 表示城市中心 */
    private Long fromPoiId;
    private LocalTime arriveTime;
    private LocalTime leaveTime;
    private Integer stayMinutes;
    private Integer travelMinutes;
    private Integer travelDistanceM;
    private BigDecimal travelCost;
    /** 该站消费估算（门票/餐饮/住宿），详情回显用 */
    private BigDecimal costEstimate;
    /** estimate / amap_driving / amap_walking / transit */
    private String travelMode;
    /** 1=用户指定（必去点），整体重算时保留 */
    private Integer locked;
}
