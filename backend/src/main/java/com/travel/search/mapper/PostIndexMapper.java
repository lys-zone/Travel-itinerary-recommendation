package com.travel.search.mapper;

import com.travel.search.PostIndexRow;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 帖子索引同步专用查询：帖子 + 作者 + 关联 POI 一次查出，避免同步时 N+1。
 */
public interface PostIndexMapper {

    String BASE_COLUMNS = """
            p.id, p.title, p.content, p.user_id AS author_id, p.cover_url,
            p.like_count, p.comment_count, p.view_count, p.created_at, p.status,
            u.nickname AS author_nickname, u.avatar AS author_avatar,
            (SELECT GROUP_CONCAT(DISTINCT pp.poi_id SEPARATOR ',')
               FROM post_poi pp WHERE pp.post_id = p.id) AS poi_ids,
            (SELECT GROUP_CONCAT(DISTINCT poi.name SEPARATOR ',')
               FROM post_poi pp JOIN poi ON poi.id = pp.poi_id
              WHERE pp.post_id = p.id) AS poi_names
            FROM post p
            LEFT JOIN user u ON u.id = p.user_id
            """;

    @Select("""
            SELECT
            """ + BASE_COLUMNS + """
            WHERE p.id > #{lastId}
              AND p.status = 1
              AND p.deleted = 0
            ORDER BY p.id ASC
            LIMIT #{limit}
            """)
    List<PostIndexRow> selectBatch(@Param("lastId") long lastId, @Param("limit") int limit);

    @Select("""
            SELECT
            """ + BASE_COLUMNS + """
            WHERE p.id = #{id}
              AND p.status = 1
              AND p.deleted = 0
            """)
    PostIndexRow selectOne(@Param("id") long id);

    @Select("SELECT COUNT(*) FROM post WHERE status = 1 AND deleted = 0")
    long countActive();
}
