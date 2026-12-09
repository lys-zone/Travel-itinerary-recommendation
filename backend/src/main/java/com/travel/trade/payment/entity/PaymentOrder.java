package com.travel.trade.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 支付单。一个订单同时只允许一笔进行中的支付（INIT/PAYING）。
 */
@Data
@TableName("payment_order")
public class PaymentOrder {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String paymentNo;
    private Long orderId;
    private Long userId;
    /** 支付渠道，当前仅 MOCK */
    private String channel;
    private Long amountCent;
    /** INIT / PAYING / SUCCESS / FAILED / CLOSED */
    private String status;
    private String thirdTradeNo;
    /** 收银台参数 JSON */
    private String prepayParams;
    private LocalDateTime paidAt;
    private LocalDateTime closedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
