package com.travel.behavior.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.behavior.entity.Interaction;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface InteractionMapper extends BaseMapper<Interaction> {

    /**
     * 批量写入埋点。INSERT IGNORE 让 event_id 唯一索引承担幂等：
     * 同一条 MQ 消息重复消费时不会产生重复记录，也不会因唯一键异常中断整批。
     */
    @Insert("""
            <script>
            INSERT IGNORE INTO interaction
                (event_id, user_id, poi_id, type, score, request_id, context_json, ts)
            VALUES
            <foreach collection="list" item="e" separator=",">
                (#{e.eventId}, #{e.userId}, #{e.poiId}, #{e.type}, #{e.score},
                 #{e.requestId}, #{e.contextJson}, #{e.ts})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("list") List<Interaction> list);
}
