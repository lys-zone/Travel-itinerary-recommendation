package com.travel.poi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalTime;

@Data
@TableName("poi_hours")
public class PoiHours {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long poiId;
    private Integer weekday;
    private LocalTime openTime;
    private LocalTime closeTime;
    private Integer isClosed;
}
