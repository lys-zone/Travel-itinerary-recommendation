package com.travel.trade.refund.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 退款申请。当前仅支持全额退款，金额由服务端按「实付 − 已退」计算。
 */
@Data
public class RefundApplyRequest {

    @Size(max = 255, message = "退款原因不能超过 255 字")
    private String reason;
}
