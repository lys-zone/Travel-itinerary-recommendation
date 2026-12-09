package com.travel.itinerary.controller;

import com.travel.common.Result;
import com.travel.itinerary.dto.ItineraryGuideVO;
import com.travel.itinerary.dto.ItineraryRelatedProductsVO;
import com.travel.itinerary.dto.ShareMetaVO;
import com.travel.itinerary.dto.SharedItineraryVO;
import com.travel.itinerary.service.ItineraryPdfService;
import com.travel.itinerary.service.ItineraryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

/**
 * 只读分享：凭 token 匿名访问，不需要登录。
 */
@Tag(name = "行程分享（只读）")
@RestController
@RequestMapping("/api/share")
@RequiredArgsConstructor
public class ShareController {

    private final ItineraryService itineraryService;
    private final ItineraryPdfService itineraryPdfService;

    @Operation(summary = "按分享 token 读取行程（只读，不含画像与参数快照）")
    @GetMapping("/itinerary/{token}")
    public Result<SharedItineraryVO> shared(@PathVariable String token) {
        return Result.ok(itineraryService.shared(token));
    }

    @Operation(summary = "按分享 token 读取行程关联商品（只读，不增加访问计数）")
    @GetMapping("/itinerary/{token}/related-products")
    public Result<ItineraryRelatedProductsVO> relatedProducts(@PathVariable String token) {
        return Result.ok(itineraryService.relatedProductsByShareToken(token));
    }

    @Operation(summary = "按分享 token 读取深度攻略（付费行程匿名不可见）")
    @GetMapping("/itinerary/{token}/guide")
    public Result<ItineraryGuideVO> guide(@PathVariable String token) {
        return Result.ok(itineraryService.guideByShareToken(token));
    }

    @Operation(summary = "按分享 token 下载行程 PDF（只读）")
    @GetMapping("/{token}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String token) {
        SharedItineraryVO shared = itineraryService.sharedForPdf(token);
        ItineraryPdfService.PdfFile pdf = itineraryPdfService.render(shared);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(pdf.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(pdf.bytes().length)
                .body(pdf.bytes());
    }

    /**
     * 分享入口页：服务端输出带 og:* 的 HTML，聊天工具可直接抓取预览，
     * 浏览器再跳转到前端只读页（/share-view/{token}）。
     * nginx 把 /share/{token} 反代到这里，对外分享地址保持不变。
     */
    @Operation(summary = "分享入口页（含 OG 元信息，跳转只读页）")
    @GetMapping(value = "/{token}/page", produces = MediaType.TEXT_HTML_VALUE)
    public String page(@PathVariable String token) {
        ShareMetaVO meta = itineraryService.shareMeta(token);
        // token 只允许字母数字与下划线/连字符，避免拼进跳转地址时产生注入
        String safeToken = token.replaceAll("[^A-Za-z0-9_-]", "");
        String target = "/share-view/" + safeToken;

        String title = HtmlUtils.htmlEscape(meta.getTitle());
        String description = HtmlUtils.htmlEscape(meta.getDescription());
        String shareUrl = HtmlUtils.htmlEscape(meta.getShareUrl());
        String imageTag = StringUtils.hasText(meta.getImageUrl())
                ? "<meta property=\"og:image\" content=\""
                        + HtmlUtils.htmlEscape(meta.getImageUrl()) + "\">"
                : "";

        return """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s · 旅荐</title>
                <meta name="description" content="%s">
                <meta property="og:site_name" content="旅荐">
                <meta property="og:type" content="website">
                <meta property="og:title" content="%s">
                <meta property="og:description" content="%s">
                <meta property="og:url" content="%s">
                %s
                <meta name="twitter:card" content="summary_large_image">
                <link rel="canonical" href="%s">
                <meta http-equiv="refresh" content="0;url=%s">
                <style>
                body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
                font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;
                color:#1d1d1f;background:#fafafa}
                .wrap{text-align:center;line-height:1.7;font-size:14px;color:#6e6e73}
                a{color:#1d1d1f}
                </style>
                </head>
                <body>
                <div class="wrap">
                <p>正在打开分享的行程…</p>
                <p><a href="%s">如果没有自动跳转，点这里继续</a></p>
                </div>
                <script>location.replace("%s")</script>
                </body>
                </html>
                """.formatted(title, description, title, description, shareUrl, imageTag,
                shareUrl, target, target, target);
    }
}
