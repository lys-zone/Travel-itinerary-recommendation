package com.travel.trade.refund.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 退款单。一个支付单同一时间只允许存在一笔未失败/未关闭的退款。
 */
@Data
@TableName("refund_order")
public class RefundOrder {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String refundNo;
    private Long orderId;
    private Long paymentId;
    private Long userId;
    private Long amountCent;
    private String reason;
    /** APPLIED / PROCESSING / SUCCESS / FAILED */
    private String status;
    private String thirdRefundNo;
    private LocalDateTime refundedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
