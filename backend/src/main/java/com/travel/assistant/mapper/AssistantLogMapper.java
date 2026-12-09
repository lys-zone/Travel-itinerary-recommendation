package com.travel.assistant.mapper;

import com.travel.assistant.entity.AssistantLog;
import com.travel.assistant.dto.AssistantLogStats;
import com.travel.assistant.dto.AssistantSourceCount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import java.util.List;

@Mapper
public interface AssistantLogMapper extends BaseMapper<AssistantLog> {

    @Select("""
            SELECT COUNT(*) AS total,
                   AVG(confidence) AS avgConfidence,
                   AVG(latency_ms) AS avgLatencyMs,
                   COALESCE(SUM(missing_json <> '[]'), 0) AS withMissing,
                   COALESCE(SUM(warnings_json <> '[]'), 0) AS withWarnings,
                   COALESCE(SUM(correct IS NOT NULL), 0) AS reviewed,
                   COALESCE(SUM(correct = 1), 0) AS correct
            FROM assistant_log
            WHERE created_at >= DATE_SUB(NOW(), INTERVAL #{days} DAY)
            """)
    AssistantLogStats selectStats(@Param("days") int days);

    @Select("""
            SELECT source, COUNT(*) AS total
            FROM assistant_log
            WHERE created_at >= DATE_SUB(NOW(), INTERVAL #{days} DAY)
            GROUP BY source
            """)
    List<AssistantSourceCount> countBySource(@Param("days") int days);
}
