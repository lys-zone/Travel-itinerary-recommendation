package com.travel.trade.payment.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class PaymentCallbackRequest {

    @NotBlank(message = "paymentNo 不能为空")
    private String paymentNo;

    /** 渠道通知金额，单位分；为空时按支付单金额处理 */
    private Long amountCent;

    /** 渠道流水号，为空时按支付单号生成确定性流水号 */
    private String thirdTradeNo;
}
