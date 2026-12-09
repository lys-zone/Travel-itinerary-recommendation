package com.travel.trade.refund.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.refund.entity.RefundOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface RefundOrderMapper extends BaseMapper<RefundOrder> {

    /** 退款成功：只有申请中/处理中的退款单可以置为成功，重复调用只生效一次 */
    @Update("UPDATE refund_order SET status = 'SUCCESS', third_refund_no = #{thirdRefundNo}, "
            + "refunded_at = #{refundedAt} WHERE id = #{id} AND status IN ('APPLIED','PROCESSING')")
    int markSuccess(@Param("id") Long id,
                    @Param("thirdRefundNo") String thirdRefundNo,
                    @Param("refundedAt") LocalDateTime refundedAt);

    /** 同一支付单是否已存在未失败/未关闭的退款 */
    @Select("SELECT COUNT(*) FROM refund_order "
            + "WHERE payment_id = #{paymentId} AND status IN ('APPLIED','PROCESSING','SUCCESS')")
    int countActiveByPayment(@Param("paymentId") Long paymentId);

    /** 订单已成功退款总额，用于计算可退金额 */
    @Select("SELECT COALESCE(SUM(amount_cent), 0) FROM refund_order "
            + "WHERE order_id = #{orderId} AND status = 'SUCCESS'")
    Long sumRefunded(@Param("orderId") Long orderId);
}
