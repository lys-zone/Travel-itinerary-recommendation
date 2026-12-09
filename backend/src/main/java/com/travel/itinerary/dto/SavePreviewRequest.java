package com.travel.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 保存预览结果：previewId 由生成接口在 preview=true 时返回。
 */
@Data
public class SavePreviewRequest {

    @NotBlank(message = "预览标识不能为空")
    @Size(max = 64, message = "预览标识过长")
    private String previewId;

    @Size(max = 64, message = "标题最多 64 个字符")
    private String title;
}
