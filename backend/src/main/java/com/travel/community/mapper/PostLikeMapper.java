package com.travel.community.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.community.entity.PostLike;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

public interface PostLikeMapper extends BaseMapper<PostLike> {

    /**
     * 幂等点赞：靠 UNIQUE(post_id, user_id) 去重。
     * 返回 1 表示本次真正新增了关系，0 表示已点过赞。
     */
    @Insert("INSERT IGNORE INTO post_like (post_id, user_id) VALUES (#{postId}, #{userId})")
    int insertIgnore(@Param("postId") Long postId, @Param("userId") Long userId);
}
