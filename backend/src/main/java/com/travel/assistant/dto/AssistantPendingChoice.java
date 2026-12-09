package com.travel.assistant.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 名称命中多条时暂存的待选状态；用户回复序号后继续执行剩余片段 */
@Data
public class AssistantPendingChoice {

    /** 当前片段之后的原始片段，选择完成后继续解析 */
    private List<String> remaining = new ArrayList<>();

    /** 候选条目 ID，顺序与返回给用户的序号一致 */
    private List<Long> candidateItemIds = new ArrayList<>();

    /** 目标 POI 候选 ID（同名/多个匹配地点时） */
    private List<Long> candidatePoiIds = new ArrayList<>();

    private String targetName;

    /** 替换类动作的目标名称，选择源条目后使用 */
    private String replacementName;

    /** 替换/添加类动作的目标 POI */
    private Long targetPoiId;

    /** 停留时长等数值参数 */
    private Integer number;

    /** 用户选定后要执行的动作：LOCATE / DELETE / REPLACE / LOCK / UNLOCK / ADD /
     *  REPLACE_POI / ADD_POI / STAY / TRAVEL / LODGING_TIME / MOVE */
    private String action = "LOCATE";

    /** 当前片段限定的天数，后续片段继承 */
    private Integer dayIndex;

    /** 候选分页页码（从 0 开始），候选超过 8 个时用于「换一批」 */
    private int page;

    /** 暂停前的撤销批次号，继续执行时合并为同一步撤销 */
    private String batchId;

    /** POI 候选快照，避免「换一批」时重新查库导致顺序漂移 */
    private List<PoiOption> candidatePois = new ArrayList<>();

    /** 一个目标地点候选的展示快照 */
    @Data
    public static class PoiOption {
        private Long id;
        private String name;
        private String label;
    }
}
