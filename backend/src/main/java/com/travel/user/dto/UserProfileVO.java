package com.travel.user.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class UserProfileVO {

    private Long id;
    private String username;
    private String nickname;
    private String avatar;
    private String email;
    private String role;
    private LocalDateTime createdAt;

    /** 画像标量维度，未填写问卷时为默认值 */
    private String pace;
    private String budgetLevel;
    private String companion;
    private Integer preferredDays;

    /** 常用出发点，未设置时前端使用本机默认/预设 */
    private String startSource;
    private String startKey;
    private String startName;
    private BigDecimal startLng;
    private BigDecimal startLat;

    /** 类别偏好，按权重降序 */
    private List<String> categories;

    /** 是否已完成问卷（categories 非空即视为完成） */
    private boolean surveyDone;
}
