package com.travel.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.user.dto.FavoriteVO;
import com.travel.user.entity.UserFavorite;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface UserFavoriteMapper extends BaseMapper<UserFavorite> {

    @Select("""
            <script>
            SELECT f.poi_id       AS poiId,
                   p.name         AS name,
                   p.category_l1  AS categoryL1,
                   p.rating       AS rating,
                   p.address      AS address,
                   p.adname       AS adname,
                   p.lng          AS lng,
                   p.lat          AS lat,
                   (SELECT CASE WHEN ph.url LIKE 'http://%'
                                THEN CONCAT('https://', SUBSTRING(ph.url, 8))
                                ELSE ph.url END
                    FROM poi_photo ph
                    WHERE ph.poi_id = p.id
                    ORDER BY ph.seq ASC
                    LIMIT 1)     AS coverUrl,
                   p.status       AS status,
                   f.created_at   AS favoriteTime
            FROM user_favorite f
            JOIN poi p ON p.id = f.poi_id
            WHERE f.user_id = #{userId}
            <if test="keyword != null and keyword != ''">
                AND p.name LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="category != null and category != ''">
                AND p.category_l1 = #{category}
            </if>
            ORDER BY f.created_at DESC, f.poi_id DESC
            LIMIT #{size} OFFSET #{offset}
            </script>
            """)
    List<FavoriteVO> listByUser(@Param("userId") Long userId,
                                @Param("keyword") String keyword,
                                @Param("category") String category,
                                @Param("offset") int offset,
                                @Param("size") int size);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM user_favorite f
            JOIN poi p ON p.id = f.poi_id
            WHERE f.user_id = #{userId}
            <if test="keyword != null and keyword != ''">
                AND p.name LIKE CONCAT('%', #{keyword}, '%')
            </if>
            <if test="category != null and category != ''">
                AND p.category_l1 = #{category}
            </if>
            </script>
            """)
    long countByUser(@Param("userId") Long userId,
                     @Param("keyword") String keyword,
                     @Param("category") String category);
}
