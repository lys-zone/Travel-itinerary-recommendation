package com.travel.rec.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class RecHomeVO {

    /** 一次推荐请求的唯一标识，前端埋点回传后可与 rec_log 关联 */
    private String requestId;

    private String modelVersion;

    /** true 表示算法服务不可用，已降级为数据库高分兜底 */
    private boolean degraded;

    /** true 表示用户坐标超出覆盖范围，算法侧放开距离限制按城市热度兜底 */
    private boolean fallback;

    private int latencyMs;

    private List<RecItemVO> items;

    private Map<String, Object> routeStats;
}
