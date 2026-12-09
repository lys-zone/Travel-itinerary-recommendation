package com.travel.itinerary.dto;

import lombok.Data;

/** 修改单段交通方式请求 */
@Data
public class TravelModeRequest {

    /** walk=步行，driving=打车，transit=公交地铁 */
    private String travelMode;
}
