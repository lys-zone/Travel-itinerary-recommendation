package com.travel.itinerary.dto;

import com.travel.itinerary.entity.ItineraryItem;
import lombok.Data;

import java.util.List;

/**
 * 手动编辑前的快照，用于单步撤销，10 分钟内有效。
 * <p>
 * DAY=单天条目快照；STRUCTURE=结构性变更（天数、夜数与参数快照）；
 * MOVE=跨天移动；COMPOSITE=多动作合并，steps 按执行顺序保存，撤销时逆序恢复。
 * 历史快照没有 kind 字段，按 DAY 处理。
 */
@Data
public class ItineraryUndoSnapshot {

    private String kind;
    /** 撤销历史里的可读描述 */
    private String label;
    /** 创建时间（epoch 毫秒），用于每步独立计算 10 分钟有效期 */
    private Long createdAt;
    /** 复合快照的批次号，用于跨同名候选请求合并成一步撤销 */
    private String batchId;
    /** COMPOSITE：本次合并的多个子快照（按执行顺序） */
    private List<ItineraryUndoSnapshot> steps;
    private Integer days;
    private Integer nights;
    private Integer dayIndex;
    private String paramsJson;
    /** STRUCTURE 快照中由本次操作新增的条目，撤销时一并删除 */
    private List<Long> itemIds;
    /** DAY 快照为当天全量条目；STRUCTURE 快照为本次操作删除的条目，撤销时恢复 */
    private List<ItineraryItem> items;
    /** STRUCTURE：本次插入的空白天序号，撤销时删除该天并把后续天前移 */
    private Integer insertedDay;
    /** STRUCTURE：本次删除的空白天序号，撤销时把后续天后移并恢复条目 */
    private Integer removedDay;
    /** MOVE：移动前后的天序号与两天全量条目，撤销时按快照重建 */
    private Integer fromDay;
    private Integer toDay;
    private List<ItineraryItem> fromItems;
    private List<ItineraryItem> toItems;
}
