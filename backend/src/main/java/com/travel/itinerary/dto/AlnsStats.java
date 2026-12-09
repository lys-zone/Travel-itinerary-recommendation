package com.travel.itinerary.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.Map;

/**
 * ALNS 求解统计（useAlns=false 时为空）。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AlnsStats {

    private Integer iterations;
    /** 实际执行迭代数（受时间预算影响） */
    private Integer executed;
    @JsonAlias("time_limit")
    private Double timeLimit;
    /** 是否因时间预算提前结束（长行程常见） */
    @JsonAlias("stopped_early")
    private Boolean stoppedEarly;
    private Double seconds;
    @JsonAlias("init_objective")
    private Double initObjective;
    @JsonAlias("best_objective")
    private Double bestObjective;
    private Double improve;
    @JsonAlias("init_score")
    private Double initScore;
    @JsonAlias("best_score")
    private Double bestScore;
    @JsonAlias("init_util")
    private Double initUtil;
    @JsonAlias("best_util")
    private Double bestUtil;
    private Integer restarts;
    @JsonAlias("total_seconds")
    private Double totalSeconds;
    @JsonAlias("destroy_use")
    private Map<String, Integer> destroyUse;
    @JsonAlias("repair_use")
    private Map<String, Integer> repairUse;
}
