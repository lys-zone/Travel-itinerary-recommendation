package com.travel.itinerary.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.entity.ItineraryItem;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface ItineraryItemMapper extends BaseMapper<ItineraryItem> {

    /**
     * 行程明细回显：联查 poi 补名称、类别与坐标（POI 被删除时这些字段为 null，条目仍返回）。
     */
    @Select("""
            SELECT i.id, i.day_index, i.seq, i.poi_id, i.item_type, i.from_poi_id,
                   i.arrive_time, i.leave_time, i.stay_minutes, i.travel_minutes,
                   i.travel_distance_m, i.travel_cost, i.cost_estimate, i.travel_mode,
                   i.locked, p.name AS poi_name, p.category_l1, p.category_l2,
                   p.lng, p.lat,
                   (SELECT CASE WHEN ph.url LIKE 'http://%'
                                THEN CONCAT('https://', SUBSTRING(ph.url, 8))
                                ELSE ph.url END
                    FROM poi_photo ph
                    WHERE ph.poi_id = p.id
                    ORDER BY ph.seq ASC
                    LIMIT 1) AS cover_url
            FROM itinerary_item i
            LEFT JOIN poi p ON p.id = i.poi_id
            WHERE i.itinerary_id = #{itineraryId}
            ORDER BY i.day_index, i.seq
            """)
    List<ItineraryItemVO> selectDetailItems(@Param("itineraryId") Long itineraryId);
}
