package com.travel.poi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("poi_photo")
public class PoiPhoto {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long poiId;
    private Integer seq;
    private String url;
    private String title;
}
