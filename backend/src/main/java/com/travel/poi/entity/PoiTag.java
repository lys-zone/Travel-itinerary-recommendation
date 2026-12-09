package com.travel.poi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

@Data
@TableName("poi_tag")
public class PoiTag {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long poiId;
    private String tag;
    private BigDecimal weight;
    private String source;
}
