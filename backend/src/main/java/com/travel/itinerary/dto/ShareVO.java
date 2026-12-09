package com.travel.itinerary.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分享结果：token、前端只读页地址与有效期。
 */
@Data
@AllArgsConstructor
public class ShareVO {

    private String shareToken;

    /** 只读分享页地址（前缀由 travel.share.base-url 配置） */
    private String shareUrl;

    /** 分享链接过期时间；到期后凭旧 token 访问返回 404，可重新生成 */
    private LocalDateTime shareExpiresAt;
}
