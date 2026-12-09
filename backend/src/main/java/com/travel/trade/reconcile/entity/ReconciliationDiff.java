package com.travel.trade.reconcile.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 对账差异。类型：LOCAL_ONLY / CHANNEL_ONLY / AMOUNT_MISMATCH / STATUS_MISMATCH。
 */
@Data
@TableName("reconciliation_diff")
public class ReconciliationDiff {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long batchId;
    private String paymentNo;
    private String type;
    private Long localAmountCent;
    private Long channelAmountCent;
    private String remark;
    private LocalDateTime createdAt;
}
