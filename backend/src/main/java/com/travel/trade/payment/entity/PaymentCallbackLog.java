package com.travel.trade.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 支付回调原文与处理结果，用于幂等、对账与问题追溯。
 */
@Data
@TableName("payment_callback_log")
public class PaymentCallbackLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String channel;
    private String paymentNo;
    private String thirdTradeNo;
    private String rawBody;
    private String signature;
    /** 1 验签通过 0 验签失败 */
    private Integer verifyResult;
    /** PENDING / SUCCESS / DUPLICATE / AMOUNT_MISMATCH / ORDER_STATUS_INVALID */
    private String processResult;
    private LocalDateTime createdAt;
}
