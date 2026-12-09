package com.travel.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.user.dto.RatingVO;
import com.travel.user.entity.UserRating;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface UserRatingMapper extends BaseMapper<UserRating> {

    @Select("""
            SELECT r.poi_id      AS poiId,
                   p.name        AS name,
                   p.category_l1 AS categoryL1,
                   r.score       AS score,
                   p.status      AS status,
                   r.updated_at  AS updatedAt
            FROM user_rating r
            JOIN poi p ON p.id = r.poi_id
            WHERE r.user_id = #{userId}
            ORDER BY r.updated_at DESC, r.poi_id DESC
            LIMIT #{size} OFFSET #{offset}
            """)
    List<RatingVO> listByUser(@Param("userId") Long userId,
                              @Param("offset") int offset,
                              @Param("size") int size);

    @Select("""
            SELECT COUNT(*)
            FROM user_rating r
            JOIN poi p ON p.id = r.poi_id
            WHERE r.user_id = #{userId}
            """)
    long countByUser(@Param("userId") Long userId);
}
