package com.travel.behavior.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("interaction")
public class Interaction {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** MQ 事件幂等键，对应唯一索引 uk_event_id；同步业务事件为空 */
    private String eventId;
    private Long userId;
    private Long poiId;
    private String type;
    private BigDecimal score;
    private String requestId;
    private String contextJson;
    private LocalDateTime ts;
}
