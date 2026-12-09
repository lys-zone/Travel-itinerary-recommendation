package com.travel.trade.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 门票/套餐核销码。
 * <p>
 * 一条订单明细按购买数量生成多个码，码值由订单、明细与序号确定，
 * 重复消费支付成功消息时依靠唯一键与 INSERT IGNORE 保证不重复发放。
 */
@Data
@TableName("ticket_code")
public class TicketCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;
    private Long orderItemId;
    private Long userId;
    private String code;
    /** UNUSED / USED / REFUNDED */
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime verifiedAt;
    private Long verifiedBy;
    private LocalDateTime createdAt;
}
