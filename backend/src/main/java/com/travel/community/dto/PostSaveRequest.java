package com.travel.community.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class PostSaveRequest {

    @NotBlank(message = "标题不能为空")
    @Size(max = 100, message = "标题不能超过 100 字")
    private String title;

    @NotBlank(message = "正文不能为空")
    @Size(max = 5000, message = "正文不能超过 5000 字")
    private String content;

    /** 已通过 /api/community/images 上传得到的图片地址，顺序即展示顺序 */
    @Size(max = 9, message = "最多上传 9 张图片")
    private List<String> imageUrls = new ArrayList<>();

    /** 关联 POI，最多 10 个 */
    @Size(max = 10, message = "最多关联 10 个 POI")
    private List<Long> poiIds = new ArrayList<>();

    /** 可选：关联自己的已完成订单，通过校验后展示「已购」 */
    private Long orderId;
}
