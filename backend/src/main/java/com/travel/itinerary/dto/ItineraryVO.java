package com.travel.itinerary.dto;

import lombok.Data;

import java.util.List;

/**
 * 行程生成结果（全部驼峰字段，与既有接口风格一致）。
 */
@Data
public class ItineraryVO {

    private Long id;
    private String title;
    /** 预览态标识：非空表示结果尚未落库，需调用保存接口才会写入 */
    private String previewId;
    private String algoVersion;
    private String requestId;
    private Integer latencyMs;
    /** true=命中去重窗口，返回的是已生成行程（未调用算法） */
    private Boolean reused;
    private PlanSummary summary;
    private List<PlanDay> days;
    /** 算法实际生效参数（含画像回落后的默认值） */
    private PlanParamsSnapshot params;
    /** ALNS 统计，useAlns=false 时为空 */
    private AlnsStats alns;
}
