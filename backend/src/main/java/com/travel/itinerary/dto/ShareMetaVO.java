package com.travel.itinerary.dto;

import lombok.Data;

/**
 * 分享入口页（服务端渲染）所需的元信息，用于社交平台抓取 OG 标题/描述/封面。
 * 无效 token 也返回通用的标题与描述，页面仍跳转到前端只读页展示空态。
 */
@Data
public class ShareMetaVO {

    private String title;
    private String description;
    /** 首站封面图（绝对地址），无图时为 null */
    private String imageUrl;
    /** 分享页绝对地址 */
    private String shareUrl;
}
