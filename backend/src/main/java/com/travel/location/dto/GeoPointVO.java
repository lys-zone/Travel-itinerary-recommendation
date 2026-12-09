package com.travel.location.dto;

import lombok.Data;

import java.math.BigDecimal;

/** 地址解析结果（供出发点选择使用）。 */
@Data
public class GeoPointVO {

    private String name;
    private String address;
    private BigDecimal lng;
    private BigDecimal lat;
}
