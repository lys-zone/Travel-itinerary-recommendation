package com.travel.community.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.community.entity.Post;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface PostMapper extends BaseMapper<Post> {

    /** 详情页浏览数自增，直接走 SQL 避免读改写竞争 */
    @Update("UPDATE post SET view_count = view_count + 1 WHERE id = #{id}")
    int incrementViewCount(@Param("id") Long id);

    /** 评论数增减，GREATEST 防止并发删除时出现负数 */
    @Update("UPDATE post SET comment_count = GREATEST(comment_count + #{delta}, 0) WHERE id = #{id}")
    int adjustCommentCount(@Param("id") Long id, @Param("delta") int delta);

    /** 点赞数增减，数据库是最终权威值，Redis 只做加速 */
    @Update("UPDATE post SET like_count = GREATEST(like_count + #{delta}, 0) WHERE id = #{id}")
    int adjustLikeCount(@Param("id") Long id, @Param("delta") int delta);
}
