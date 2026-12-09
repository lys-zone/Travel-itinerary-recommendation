package com.travel.itinerary.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 撤销历史：按时间倒序（第一个是最新一步），点第 N 步回退到该步执行之前。
 */
@Data
public class ItineraryUndoHistoryVO {

    /** 整份撤销记录剩余有效秒数 */
    private Integer expiresIn;
    private List<Step> steps = new ArrayList<>();

    @Data
    public static class Step {
        /** 第几步（1=最新）；撤销时传该值表示回退这么多步 */
        private Integer index;
        /** 可读描述，例如「删除第 2 天的「西湖」」 */
        private String label;
        /** DAY / STRUCTURE / MOVE / COMPOSITE / INVALID */
        private String kind;
        /** 记录损坏或已失效时前端禁用该步 */
        private boolean invalid;
    }
}
