package com.travel.community.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 社区帖子。删除采用软删除（deleted=1），保留审计与恢复能力。
 */
@Data
@TableName("post")
public class Post {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    /** 关联的已完成订单 ID；未关联为空 */
    private Long orderId;
    /** 1=已购晒单 */
    private Integer verifiedPurchase;
    private String title;
    private String content;
    /** 封面取第一张图 */
    private String coverUrl;
    /** 1 正常 0 隐藏 2 待审核 */
    private Integer status;
    private Integer likeCount;
    private Integer commentCount;
    private Integer viewCount;
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
