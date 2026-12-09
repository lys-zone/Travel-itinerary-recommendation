package com.travel.trade.fulfillment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.trade.fulfillment.entity.UserEntitlement;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface UserEntitlementMapper extends BaseMapper<UserEntitlement> {

    /**
     * 幂等开通权益：已存在则刷新来源订单并重新置为有效（支持退款后重新购买）。
     * 重复消费同一支付成功消息时字段不变，影响行数为 0。
     */
    @Insert("INSERT INTO user_entitlement (user_id, entitlement_code, source_order_id, status, expire_at) "
            + "VALUES (#{userId}, #{entitlementCode}, #{sourceOrderId}, 1, #{expireAt}) "
            + "ON DUPLICATE KEY UPDATE status = 1, source_order_id = #{sourceOrderId}, "
            + "expire_at = #{expireAt}, revoked_at = NULL")
    int upsert(@Param("userId") Long userId,
               @Param("entitlementCode") String entitlementCode,
               @Param("sourceOrderId") Long sourceOrderId,
               @Param("expireAt") LocalDateTime expireAt);

    /** 退款成功后回收该订单开通的权益 */
    @Update("UPDATE user_entitlement SET status = 0, revoked_at = #{revokedAt} "
            + "WHERE source_order_id = #{sourceOrderId} AND status = 1")
    int revokeByOrderId(@Param("sourceOrderId") Long sourceOrderId,
                        @Param("revokedAt") LocalDateTime revokedAt);
}
