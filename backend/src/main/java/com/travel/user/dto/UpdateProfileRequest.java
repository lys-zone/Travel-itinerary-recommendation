package com.travel.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 个人资料编辑：昵称必填，头像为预设头像标识（空串表示恢复默认首字母头像）。
 */
@Data
public class UpdateProfileRequest {

    @NotBlank(message = "昵称不能为空")
    @Size(max = 32, message = "昵称最多 32 个字符")
    private String nickname;

    @Size(max = 64, message = "头像标识最多 64 个字符")
    private String avatar;
}
