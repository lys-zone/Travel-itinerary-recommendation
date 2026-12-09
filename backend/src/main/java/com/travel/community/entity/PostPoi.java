package com.travel.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 帖子与 POI 的多对多关联；复合主键，插入与按帖子查询即可满足当前需求。
 */
@Data
@TableName("post_poi")
public class PostPoi {

    @TableId(value = "post_id", type = IdType.INPUT)
    private Long postId;

    private Long poiId;
}
