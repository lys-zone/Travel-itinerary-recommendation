package com.travel.poi.dto;

import com.travel.poi.entity.Poi;
import com.travel.poi.entity.PoiHours;
import com.travel.poi.entity.PoiPhoto;
import lombok.Data;

import java.util.List;

@Data
public class PoiDetailVO {

    private Poi poi;
    private List<String> tags;
    private List<PoiPhoto> photos;
    private List<PoiHours> hours;
}
