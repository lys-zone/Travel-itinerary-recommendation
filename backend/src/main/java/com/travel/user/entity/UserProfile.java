package com.travel.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

@Data
@TableName("user_profile")
public class UserProfile {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String pace;
    private String budgetLevel;
    private String companion;
    private Integer preferredDays;

    /** 常用出发点：preset / poi / geolocation / address */
    private String startSource;
    /** 预设出发点 key，自定义时为空 */
    private String startKey;
    private String startName;
    private BigDecimal startLng;
    private BigDecimal startLat;
}
