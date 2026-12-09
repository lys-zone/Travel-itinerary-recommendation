package com.travel.poi.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.poi.dto.PoiSearchQuery;
import com.travel.poi.dto.PoiVO;
import com.travel.poi.entity.Poi;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

public interface PoiMapper extends BaseMapper<Poi> {

    List<PoiVO> search(@Param("q") PoiSearchQuery query,
                       @Param("excludeId") Long excludeId,
                       @Param("offset") int offset,
                       @Param("limit") int limit);

    long countSearch(@Param("q") PoiSearchQuery query,
                     @Param("excludeId") Long excludeId);

    @Select("SELECT category_l1 AS name, COUNT(*) AS count FROM poi"
            + " WHERE status = 1 AND category_l1 IS NOT NULL"
            + " GROUP BY category_l1 ORDER BY count DESC")
    List<Map<String, Object>> categoryStats();

    /** 只查上下架状态（主键查询），供详情缓存命中后校验，避免下架后仍返回旧缓存 */
    @Select("SELECT status FROM poi WHERE id = #{id}")
    Integer selectStatusById(@Param("id") Long id);
}
