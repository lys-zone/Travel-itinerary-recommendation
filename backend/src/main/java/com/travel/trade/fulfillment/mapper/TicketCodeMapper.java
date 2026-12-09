package com.travel.trade.fulfillment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.fulfillment.entity.TicketCode;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface TicketCodeMapper extends BaseMapper<TicketCode> {

    /** 幂等发放核销码：码值确定，重复消费时命中唯一键直接忽略 */
    @Insert("INSERT IGNORE INTO ticket_code (order_id, order_item_id, user_id, code, status, expire_at) "
            + "VALUES (#{orderId}, #{orderItemId}, #{userId}, #{code}, 'UNUSED', #{expireAt})")
    int insertIgnore(@Param("orderId") Long orderId,
                     @Param("orderItemId") Long orderItemId,
                     @Param("userId") Long userId,
                     @Param("code") String code,
                     @Param("expireAt") LocalDateTime expireAt);

    /** 核销：仅 UNUSED 可以置为 USED，条件更新保证并发下只成功一次 */
    @Update("UPDATE ticket_code SET status = 'USED', verified_at = #{verifiedAt}, verified_by = #{verifiedBy} "
            + "WHERE code = #{code} AND status = 'UNUSED'")
    int verify(@Param("code") String code,
               @Param("verifiedBy") Long verifiedBy,
               @Param("verifiedAt") LocalDateTime verifiedAt);

    /** 退款成功后作废该订单未使用的核销码，已核销的保持 USED */
    @Update("UPDATE ticket_code SET status = 'REFUNDED' "
            + "WHERE order_id = #{orderId} AND status = 'UNUSED'")
    int refundByOrderId(@Param("orderId") Long orderId);

    /** 统计订单内已核销的核销码数量，用于阻止已使用门票退款 */
    @Select("SELECT COUNT(*) FROM ticket_code WHERE order_id = #{orderId} AND status = 'USED'")
    int countUsedByOrderId(@Param("orderId") Long orderId);
}
