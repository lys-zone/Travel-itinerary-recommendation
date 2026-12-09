package com.travel.trade.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.payment.entity.PaymentOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface PaymentOrderMapper extends BaseMapper<PaymentOrder> {

    /** 退款时锁定支付单行，保证同一支付单只产生一笔退款 */
    @Select("SELECT * FROM payment_order WHERE id = #{id} FOR UPDATE")
    PaymentOrder selectByIdForUpdate(@Param("id") Long id);

    /** 只有进行中的支付单可以置为成功，并发回调下只有一次生效 */
    @Update("UPDATE payment_order SET status = 'SUCCESS', third_trade_no = #{thirdTradeNo}, paid_at = #{paidAt} "
            + "WHERE id = #{id} AND status IN ('INIT','PAYING')")
    int markSuccess(@Param("id") Long id,
                    @Param("thirdTradeNo") String thirdTradeNo,
                    @Param("paidAt") LocalDateTime paidAt);

    /** 订单关闭时同步关闭仍在进行中的支付单 */
    @Update("UPDATE payment_order SET status = 'CLOSED', closed_at = #{closedAt} "
            + "WHERE order_id = #{orderId} AND status IN ('INIT','PAYING')")
    int closeActiveByOrderId(@Param("orderId") Long orderId,
                             @Param("closedAt") LocalDateTime closedAt);
}
