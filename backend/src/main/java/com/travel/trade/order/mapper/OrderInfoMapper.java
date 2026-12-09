package com.travel.trade.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.order.entity.OrderInfo;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface OrderInfoMapper extends BaseMapper<OrderInfo> {

    /** 发起支付时锁定订单行，保证同一订单只创建一笔进行中的支付单 */
    @Select("SELECT * FROM order_info WHERE order_no = #{orderNo} AND user_id = #{userId} FOR UPDATE")
    OrderInfo selectForUpdate(@Param("orderNo") String orderNo, @Param("userId") Long userId);

    /** 退款时锁定订单行，避免并发申请 */
    @Select("SELECT * FROM order_info WHERE id = #{id} FOR UPDATE")
    OrderInfo selectByIdForUpdate(@Param("id") Long id);

    /** 支付成功后置为已支付，只有待支付订单可以流转 */
    @Update("UPDATE order_info SET status = 'PAID', paid_at = #{paidAt} "
            + "WHERE id = #{id} AND status = 'PENDING_PAY'")
    int markPaid(@Param("id") Long id, @Param("paidAt") LocalDateTime paidAt);

    /** 开始履约：只有已支付订单可以流转，重复消费时影响行数为 0 */
    @Update("UPDATE order_info SET status = 'FULFILLING' "
            + "WHERE id = #{id} AND status = 'PAID'")
    int markFulfilling(@Param("id") Long id);

    /** 履约完成：允许从 PAID/FULFILLING 流入，completed_at 只写一次 */
    @Update("UPDATE order_info SET status = 'COMPLETED', completed_at = #{completedAt} "
            + "WHERE id = #{id} AND status IN ('PAID', 'FULFILLING')")
    int markCompleted(@Param("id") Long id, @Param("completedAt") LocalDateTime completedAt);

    /** 申请退款：已支付/履约中/已完成可以进入退款中，只有一次能成功 */
    @Update("UPDATE order_info SET status = 'REFUNDING' "
            + "WHERE id = #{id} AND status IN ('PAID', 'FULFILLING', 'COMPLETED')")
    int markRefunding(@Param("id") Long id);

    /** 退款成功：只有退款中订单可以流转到已退款 */
    @Update("UPDATE order_info SET status = 'REFUNDED' "
            + "WHERE id = #{id} AND status = 'REFUNDING'")
    int markRefunded(@Param("id") Long id);

    /**
     * 仅 PENDING_PAY 可以取消/关闭，条件更新保证并发下只有一次生效。
     * 影响行数为 0 说明订单已被支付或已被其他线程关闭。
     */
    @Update("UPDATE order_info SET status = #{toStatus}, cancelled_at = #{time}, close_reason = #{reason} "
            + "WHERE id = #{id} AND status = 'PENDING_PAY'")
    int closePending(@Param("id") Long id,
                     @Param("toStatus") String toStatus,
                     @Param("time") LocalDateTime time,
                     @Param("reason") String reason);
}
