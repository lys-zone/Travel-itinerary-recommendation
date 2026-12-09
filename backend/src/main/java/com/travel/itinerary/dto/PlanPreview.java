package com.travel.itinerary.dto;

import com.travel.itinerary.entity.Itinerary;
import lombok.Data;

import java.util.List;

/**
 * 预览缓存：生成结果暂存 Redis，确认保存时再落库。
 * 只保存恢复落库与响应所需的数据，不做额外加工。
 */
@Data
public class PlanPreview {

    private Long userId;
    /** 尚未落库的主表实体（id 为空） */
    private Itinerary itinerary;
    private List<PlanDay> days;
    /** 算法原始响应，用于保存后返回与预览一致的统计与参数 */
    private AlgoPlanResponse response;
}
