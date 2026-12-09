package com.travel.itinerary.service;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.dto.SharedItineraryVO;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 行程 PDF 生成：把详情（本人）或只读分享数据渲染为 A4 文档。
 * <p>
 * 中文依赖 classpath 内置字体；POI 封面在服务端预取后转 data URI 嵌入，
 * 单张失败只降级为文字色块，不影响整份文档生成。
 */
@Slf4j
@Service
public class ItineraryPdfService {

    private static final String FONT_FAMILY = "LXGW";
    private static final String FONT_PATH = "fonts/LXGWWenKai-Regular.ttf";
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M 月 d 日");
    private static final String[] WEEKDAYS = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
    private static final Map<String, String> MODE_TEXT = Map.of(
            "walk", "步行", "driving", "打车", "transit", "公交地铁");
    private static final int MAX_IMAGE_BYTES = 3 * 1024 * 1024;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(6);

    @PreDestroy
    void shutdown() {
        imageExecutor.shutdownNow();
    }

    public PdfFile render(ItineraryDetailVO detail) {
        return render(new PdfData(detail.getTitle(), detail.getStartDate(), detail.getDayCount(),
                detail.getNights(), detail.getTotalCost(), detail.getTotalTravelMinutes(),
                detail.getTotalDistanceM(), detail.getStatus(), detail.getDays()));
    }

    public PdfFile render(SharedItineraryVO shared) {
        return render(new PdfData(shared.getTitle(), shared.getStartDate(), shared.getDayCount(),
                shared.getNights(), shared.getTotalCost(), shared.getTotalTravelMinutes(),
                shared.getTotalDistanceM(), shared.getStatus(), shared.getDays()));
    }

    private PdfFile render(PdfData data) {
        Map<String, String> images = preloadCovers(data.days());
        String html = buildHtml(data, images);
        byte[] bytes = renderPdf(html);
        return new PdfFile(bytes, filename(data.title()));
    }

    /** 预取所有 POI 封面，失败返回 null 由模板降级为色块。 */
    private Map<String, String> preloadCovers(List<ItineraryDayVO> days) {
        Set<String> urls = new LinkedHashSet<>();
        if (days != null) {
            for (ItineraryDayVO day : days) {
                if (day.getItems() == null) {
                    continue;
                }
                for (ItineraryItemVO item : day.getItems()) {
                    if (StringUtils.hasText(item.getCoverUrl())) {
                        urls.add(item.getCoverUrl());
                    }
                }
            }
        }
        Map<String, String> images = new ConcurrentHashMap<>();
        if (urls.isEmpty()) {
            return images;
        }
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (String url : urls) {
            futures.add(CompletableFuture
                    .supplyAsync(() -> fetchDataUri(url), imageExecutor)
                    .thenAccept(dataUri -> {
                        if (dataUri != null) {
                            images.put(url, dataUri);
                        }
                    }));
        }
        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .orTimeout(8, TimeUnit.SECONDS)
                    .join();
        } catch (RuntimeException e) {
            log.warn("PDF 封面预取超时或失败：{}", e.getMessage());
        }
        return images;
    }

    private String fetchDataUri(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(4))
                    .header("User-Agent", "Mozilla/5.0")
                    .GET()
                    .build();
            HttpResponse<byte[]> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofByteArray());
            byte[] body = response.body();
            if (response.statusCode() != 200 || body == null || body.length == 0
                    || body.length > MAX_IMAGE_BYTES) {
                return null;
            }
            String type = response.headers().firstValue("Content-Type").orElse("image/jpeg");
            if (!type.startsWith("image/")) {
                return null;
            }
            return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(body);
        } catch (Exception e) {
            log.debug("PDF 封面下载失败 {}：{}", url, e.getMessage());
            return null;
        }
    }

    private byte[] renderPdf(String html) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useFont(() -> {
                try {
                    return new ClassPathResource(FONT_PATH).getInputStream();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, FONT_FAMILY);
            builder.withHtmlContent(html, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            log.error("行程 PDF 渲染失败", e);
            throw new BizException(ErrorCode.SERVER_ERROR, "PDF 生成失败，请稍后重试");
        }
    }

    private String buildHtml(PdfData data, Map<String, String> images) {
        StringBuilder html = new StringBuilder(8192);
        html.append("""
                <!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8" />
                <style>
                @page { size: A4; margin: 14mm 13mm 15mm; }
                * { box-sizing: border-box; }
                body { margin:0; font-family:'LXGW', sans-serif; color:#1d1d1f;
                       font-size:10pt; line-height:1.55; }
                .cover { border-bottom:1px solid #e5e5e7; padding-bottom:10px; margin-bottom:4px; }
                .eyebrow { margin:0; font-size:8pt; color:#8a8a8e; letter-spacing:0.08em; }
                h1 { margin:5px 0 2px; font-size:20pt; font-weight:normal; line-height:1.3; }
                .cover .meta { margin:0; color:#6e6e73; font-size:9pt; }
                .stats { width:100%; border-collapse:collapse; margin-top:10px; }
                .stats td { width:25%; padding:6px 8px 0 0; vertical-align:top; }
                .stats b { display:block; font-size:13pt; font-weight:normal; }
                .stats span { font-size:8pt; color:#8a8a8e; }
                .day { margin-top:13px; page-break-inside:avoid; }
                .day-head { border-left:3px solid #2f6f4e; padding-left:8px; margin-bottom:6px; }
                .day-title { font-size:13pt; }
                .day-date { color:#8a8a8e; font-size:9pt; margin-left:6px; }
                .day-sum { color:#8a8a8e; font-size:8.5pt; margin-left:8px; }
                .item { width:100%; border-collapse:collapse; margin-bottom:7px; page-break-inside:avoid; }
                .item td { vertical-align:top; }
                .item .thumb { width:48px; padding-right:8px; }
                .item .thumb img { width:44px; height:44px; border-radius:5px; }
                .item .thumb .ph { width:44px; height:44px; border-radius:5px; background:#eef3ef;
                                   color:#2f6f4e; text-align:center; line-height:44px; font-size:14pt; }
                .item .name { font-size:10.5pt; }
                .item .meta { color:#6e6e73; font-size:8.5pt; }
                .item .leg { color:#8a8a8e; font-size:8pt; margin-top:1px; }
                .tag { font-size:7.5pt; color:#b25e09; border:1px solid #e8c9a0;
                       border-radius:6px; padding:0 4px; margin-left:4px; }
                .note { margin-top:10px; color:#8a8a8e; font-size:8.5pt; }
                .foot { margin-top:16px; border-top:1px solid #e5e5e7; padding-top:6px;
                        color:#8a8a8e; font-size:8pt; text-align:center; }
                </style></head><body>
                """);

        html.append("<div class=\"cover\"><p class=\"eyebrow\">旅荐 · 行程单</p><h1>")
                .append(escape(data.title()))
                .append("</h1><p class=\"meta\">")
                .append(escape(coverMeta(data)))
                .append("</p>");
        html.append("<table class=\"stats\"><tr>")
                .append(statCell(money(data.totalCost()), "预估花费"))
                .append(statCell((nvl(data.totalTravelMinutes()) + " 分"), "交通"))
                .append(statCell(distance(data.totalDistanceM()), "距离"))
                .append(statCell(nvl(data.dayCount()) + " 天", "时长"))
                .append("</tr></table></div>");

        if ("draft".equals(data.status())) {
            html.append("<p class=\"note\">注：这份行程有硬约束未完全满足，仅供参考。</p>");
        }

        if (data.days() != null) {
            for (ItineraryDayVO day : data.days()) {
                appendDay(html, day, images);
            }
        }
        html.append("<p class=\"foot\">由 旅荐 生成 · 行程时间为预估值，出行前请以实际营业与交通为准</p>")
                .append("</body></html>");
        return html.toString();
    }

    private void appendDay(StringBuilder html, ItineraryDayVO day, Map<String, String> images) {
        html.append("<div class=\"day\"><div class=\"day-head\"><span class=\"day-title\">第 ")
                .append(nvl(day.getDayIndex())).append(" 天</span>");
        String date = dateText(day.getDate());
        if (StringUtils.hasText(date)) {
            html.append("<span class=\"day-date\">").append(escape(date)).append("</span>");
        }
        html.append("<span class=\"day-sum\">交通 ").append(nvl(day.getTravelMinutes()))
                .append(" 分钟 · ").append(money(day.getCost())).append("</span></div>");
        if (day.getItems() != null) {
            for (ItineraryItemVO item : day.getItems()) {
                appendItem(html, item, images);
            }
        }
        html.append("</div>");
    }

    private void appendItem(StringBuilder html, ItineraryItemVO item, Map<String, String> images) {
        html.append("<table class=\"item\"><tr><td class=\"thumb\">");
        String dataUri = item.getCoverUrl() == null ? null : images.get(item.getCoverUrl());
        if (dataUri != null) {
            html.append("<img src=\"").append(dataUri).append("\" alt=\"\" />");
        } else {
            html.append("<div class=\"ph\">").append(escape(blockText(item))).append("</div>");
        }
        html.append("</td><td>");
        if (StringUtils.hasText(item.getPoiName())) {
            html.append("<div class=\"name\">").append(escape(item.getPoiName()));
            if (Boolean.TRUE.equals(item.getMustVisit())) {
                html.append("<span class=\"tag\">必去</span>");
            }
            html.append("</div>");
        }

        List<String> meta = new ArrayList<>();
        if (item.getArriveTime() != null) {
            meta.add(timeText(item.getArriveTime()) + "–" + timeText(item.getLeaveTime()));
        }
        if ("lodging".equals(item.getItemType())) {
            meta.add("当晚住宿");
        } else if (item.getStayMinutes() != null && item.getStayMinutes() > 0) {
            meta.add("停留 " + item.getStayMinutes() + " 分钟");
        }
        String category = StringUtils.hasText(item.getCategoryL2())
                ? item.getCategoryL2() : item.getCategoryL1();
        if (StringUtils.hasText(category)) {
            meta.add(category);
        }
        BigDecimal cost = item.getCostEstimate();
        if (cost != null && cost.compareTo(BigDecimal.ZERO) > 0) {
            meta.add("预计 " + money(cost));
        }
        if (!meta.isEmpty()) {
            html.append("<div class=\"meta\">").append(escape(String.join(" · ", meta)))
                    .append("</div>");
        }
        String leg = legText(item);
        if (StringUtils.hasText(leg)) {
            html.append("<div class=\"leg\">").append(escape(leg)).append("</div>");
        }
        html.append("</td></tr></table>");
    }

    private String coverMeta(PdfData data) {
        List<String> parts = new ArrayList<>();
        if (data.startDate() != null) {
            parts.add(data.startDate() + " 起");
        }
        parts.add(nvl(data.dayCount()) + " 天 " + nvl(data.nights()) + " 晚");
        parts.add("draft".equals(data.status()) ? "草稿" : "已生成");
        return String.join(" · ", parts);
    }

    private String dateText(LocalDate date) {
        if (date == null) {
            return "";
        }
        return date.format(MONTH_DAY) + " · " + WEEKDAYS[Math.floorMod(date.getDayOfWeek().getValue(), 7)];
    }

    private String legText(ItineraryItemVO item) {
        List<String> parts = new ArrayList<>();
        int minutes = item.getTravelMinutes() == null ? 0 : item.getTravelMinutes();
        int meters = item.getTravelDistanceM() == null ? 0 : item.getTravelDistanceM();
        if (minutes > 0 || meters > 0) {
            String mode = MODE_TEXT.getOrDefault(item.getTravelMode(), "车程");
            parts.add(mode + (minutes > 0 ? " " + minutes + " 分钟" : ""));
            if (meters > 0) {
                parts.add(distance(meters));
            }
            if (item.getTravelCost() != null
                    && item.getTravelCost().compareTo(BigDecimal.ZERO) > 0) {
                parts.add(money(item.getTravelCost()));
            }
        }
        return String.join(" · ", parts);
    }

    private static String statCell(String value, String label) {
        return "<td><b>" + escape(value) + "</b><span>" + escape(label) + "</span></td>";
    }

    private static String blockText(ItineraryItemVO item) {
        if ("meal".equals(item.getItemType())) {
            return "餐";
        }
        if ("lodging".equals(item.getItemType())) {
            return "宿";
        }
        String category = item.getCategoryL1();
        return StringUtils.hasText(category) ? category.substring(0, 1) : "景";
    }

    private static String timeText(LocalTime time) {
        return time == null ? "" : time.format(HHMM);
    }

    private static String money(BigDecimal value) {
        return "¥" + Math.round(value == null ? 0 : value.doubleValue());
    }

    private static String distance(Integer meters) {
        int value = meters == null ? 0 : meters;
        if (value <= 0) {
            return "0 m";
        }
        return value >= 1000 ? String.format("%.1f km", value / 1000.0) : value + " m";
    }

    private static String escape(String text) {
        // 按 UTF-8 转义：只处理 & < > " '，中文与 · 等字符保持原样，
        // 否则会输出 &middot; 这类 XML 未声明的实体导致解析失败
        return HtmlUtils.htmlEscape(text == null ? "" : text, StandardCharsets.UTF_8.name());
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private String filename(String title) {
        return safeBase(title) + ".pdf";
    }

    private String safeBase(String title) {
        String base = StringUtils.hasText(title) ? title.trim() : "行程";
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n]", " ").replaceAll("\\s+", " ").trim();
        if (base.length() > 60) {
            base = base.substring(0, 60);
        }
        return base.isEmpty() ? "行程" : base;
    }

    public record PdfFile(byte[] bytes, String filename) {
    }

    private record PdfData(String title, LocalDate startDate, Integer dayCount, Integer nights,
                           BigDecimal totalCost, Integer totalTravelMinutes, Integer totalDistanceM,
                           String status, List<ItineraryDayVO> days) {
    }
}
