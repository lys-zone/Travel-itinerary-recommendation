package com.travel.search.mapper;

import com.travel.search.PoiIndexRow;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * POI 索引同步专用查询。
 * <p>
 * 按主键游标分页，避免大偏移量；标签与封面在 SQL 内聚合，减少往返次数。
 */
public interface PoiIndexMapper {

    @Select("""
            SELECT p.id, p.name, p.address, p.category_l1, p.category_l2, p.category_l3,
                   p.adname, p.adcode, p.business_area, p.geohash, p.group_key, p.fee_type,
                   CASE p.category_l1
                       WHEN '风景名胜' THEN 0
                       WHEN '科教文化服务' THEN 1
                       WHEN '餐饮服务' THEN 2
                       WHEN '购物服务' THEN 3
                       WHEN '住宿服务' THEN 4
                       ELSE 5
                   END AS category_rank,
                   p.rating, p.avg_cost, p.lng, p.lat,
                   p.plannable, p.status, p.updated_at,
                   (SELECT GROUP_CONCAT(DISTINCT t.tag ORDER BY t.weight DESC SEPARATOR ',')
                      FROM poi_tag t
                     WHERE t.poi_id = p.id) AS tags,
                   (SELECT CASE WHEN ph.url LIKE 'http://%'
                                THEN CONCAT('https://', SUBSTRING(ph.url, 8))
                                ELSE ph.url END
                      FROM poi_photo ph
                     WHERE ph.poi_id = p.id
                     ORDER BY ph.seq ASC
                     LIMIT 1) AS cover_url
              FROM poi p
             WHERE p.id > #{lastId}
               AND p.status = 1
             ORDER BY p.id ASC
             LIMIT #{limit}
            """)
    List<PoiIndexRow> selectBatch(@Param("lastId") long lastId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM poi WHERE status = 1")
    long countActive();

    @Select("""
            SELECT p.id, p.name, p.address, p.category_l1, p.category_l2, p.category_l3,
                   p.adname, p.adcode, p.business_area, p.geohash, p.group_key, p.fee_type,
                   CASE p.category_l1
                       WHEN '风景名胜' THEN 0
                       WHEN '科教文化服务' THEN 1
                       WHEN '餐饮服务' THEN 2
                       WHEN '购物服务' THEN 3
                       WHEN '住宿服务' THEN 4
                       ELSE 5
                   END AS category_rank,
                   p.rating, p.avg_cost, p.lng, p.lat,
                   p.plannable, p.status, p.updated_at,
                   (SELECT GROUP_CONCAT(DISTINCT t.tag ORDER BY t.weight DESC SEPARATOR ',')
                      FROM poi_tag t
                     WHERE t.poi_id = p.id) AS tags,
                   (SELECT CASE WHEN ph.url LIKE 'http://%'
                                THEN CONCAT('https://', SUBSTRING(ph.url, 8))
                                ELSE ph.url END
                      FROM poi_photo ph
                     WHERE ph.poi_id = p.id
                     ORDER BY ph.seq ASC
                     LIMIT 1) AS cover_url
              FROM poi p
             WHERE p.id = #{id}
               AND p.status = 1
            """)
    PoiIndexRow selectOne(@Param("id") long id);
}
