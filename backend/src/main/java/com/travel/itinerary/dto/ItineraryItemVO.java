package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 行程条目回显（从 itinerary_item 联查 poi 得到名称与坐标）。
 */
@Data
public class ItineraryItemVO {

    /** 条目 ID，行程内编辑（替换/锁定）时定位 */
    private Long id;
    /** 同一天内的顺序，从 1 开始 */
    private Integer seq;
    /** 仅用于服务端按天分组，前端从所属 day 已能得知 */
    @JsonIgnore
    private Integer dayIndex;
    private Long poiId;
    private String poiName;
    /** 首张图片（https），供 PDF 封面缩略图使用 */
    private String coverUrl;
    private String categoryL1;
    private String categoryL2;
    /** visit / meal / lodging */
    private String itemType;
    private Long fromPoiId;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime arriveTime;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime leaveTime;
    private Integer stayMinutes;
    private Integer travelMinutes;
    private Integer travelDistanceM;
    /** 本段交通费 */
    private BigDecimal travelCost;
    /** 该站消费估算（门票/餐饮/住宿） */
    private BigDecimal costEstimate;
    private String travelMode;
    private Double lng;
    private Double lat;
    /** 1=用户指定（必去点），不对外暴露，转为 mustVisit */
    @JsonIgnore
    private Integer locked;
    private Boolean mustVisit;
}
