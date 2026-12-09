package com.travel.poi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * POI 主表。raw_json 字段体积大且仅用于溯源，不映射到实体，避免列表查询拖慢。
 */
@Data
@TableName("poi")
public class Poi {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String amapId;
    private String name;
    private String typecode;
    private String categoryL1;
    private String categoryL2;
    private String categoryL3;
    private String cityAdcode;
    private String adcode;
    private String pname;
    private String cityname;
    private String adname;
    private String address;
    private String businessArea;
    private String tel;
    private BigDecimal rating;
    private BigDecimal avgCost;
    private BigDecimal ticketPrice;
    private String openTimeRaw;
    private BigDecimal lng;
    private BigDecimal lat;
    private String geohash;
    private String source;
    private Integer status;
    private String groupKey;
    private Integer plannable;
    private Integer feeType;
}
