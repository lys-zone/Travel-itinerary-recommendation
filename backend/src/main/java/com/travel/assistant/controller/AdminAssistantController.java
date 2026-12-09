package com.travel.assistant.controller;

import com.travel.assistant.dto.AssistantLogStats;
import com.travel.assistant.service.AssistantLogService;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端评测；SecurityConfig 限制 /api/admin/** 需要 ROLE_ADMIN。 */
@Tag(name = "智能助手评测")
@RestController
@RequestMapping("/api/admin/assistant")
@RequiredArgsConstructor
public class AdminAssistantController {

    private final AssistantLogService assistantLogService;

    @Operation(summary = "解析日志统计（accuracy 仅基于人工反馈样本）")
    @GetMapping("/metrics")
    public Result<AssistantLogStats> metrics(@RequestParam(defaultValue = "7") int days) {
        if (days < 1 || days > 90) {
            throw new BizException(ErrorCode.INVALID_PARAM, "days 必须在 1~90 之间");
        }
        return Result.ok(assistantLogService.stats(days));
    }

    @Operation(summary = "标记一条解析结果是否正确")
    @PutMapping("/logs/{id}/feedback")
    public Result<Void> feedback(@PathVariable Long id, @RequestParam boolean correct) {
        assistantLogService.feedback(id, correct);
        return Result.ok(null);
    }
}
