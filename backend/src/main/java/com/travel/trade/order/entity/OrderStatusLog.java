package com.travel.trade.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 订单状态流转日志，用于排查与前端时间线展示。
 */
@Data
@TableName("order_status_log")
public class OrderStatusLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;
    private String fromStatus;
    private String toStatus;
    /** USER / SYSTEM / ADMIN / CHANNEL */
    private String operatorType;
    private Long operatorId;
    private String remark;
    private LocalDateTime createdAt;
}
