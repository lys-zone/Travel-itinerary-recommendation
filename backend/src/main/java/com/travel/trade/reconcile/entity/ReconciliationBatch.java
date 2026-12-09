package com.travel.trade.reconcile.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 对账批次。(bill_date, channel) 唯一，重复执行时覆盖同一批次。
 */
@Data
@TableName("reconciliation_batch")
public class ReconciliationBatch {

    @TableId(type = IdType.AUTO)
    private Long id;

    private LocalDate billDate;
    private String channel;
    private Integer totalCount;
    private Long totalAmountCent;
    private Integer diffCount;
    /** RUNNING / DONE / FAILED */
    private String status;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
}
