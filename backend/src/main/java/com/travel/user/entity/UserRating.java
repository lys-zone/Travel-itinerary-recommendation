package com.travel.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("user_rating")
public class UserRating {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long poiId;
    private Integer score;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
