package com.travel.assistant.controller;

import com.travel.assistant.dto.AssistantDraftResult;
import com.travel.assistant.dto.ChatConversationVO;
import com.travel.assistant.dto.ChatMessageVO;
import com.travel.assistant.dto.ChatRequest;
import com.travel.assistant.dto.ExplainRequest;
import com.travel.assistant.dto.ExplainResult;
import com.travel.assistant.dto.ItineraryAdjustRequest;
import com.travel.assistant.dto.ItineraryAdjustResult;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.service.AssistantChatService;
import com.travel.assistant.service.AssistantDraftService;
import com.travel.assistant.service.AssistantLogService;
import com.travel.assistant.service.ExplainService;
import com.travel.assistant.service.ItineraryAdjustmentService;
import com.travel.assistant.service.IntentParser;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.common.Result;
import com.travel.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@Tag(name = "智能助手")
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private final IntentParser intentParser;
    private final AssistantDraftService assistantDraftService;
    private final AssistantChatService assistantChatService;
    private final ExplainService explainService;
    private final ItineraryAdjustmentService itineraryAdjustmentService;
    private final AssistantLogService assistantLogService;

    @Operation(summary = "把自然语言旅行需求解析为行程规划参数")
    @PostMapping("/parse")
    public Result<IntentResult> parse(@AuthenticationPrincipal LoginUser user,
                                      @Valid @RequestBody IntentParseRequest request,
                                      HttpServletRequest httpRequest) {
        validateText(request);
        long started = System.nanoTime();
        IntentResult result = intentParser.parse(request);
        int latencyMs = (int) ((System.nanoTime() - started) / 1_000_000);
        assistantLogService.record(request, result, user == null ? null : user.id(),
                httpRequest.getRemoteAddr() + "|" + httpRequest.getHeader("User-Agent"), latencyMs);
        return Result.ok(result);
    }

    @Operation(summary = "一句话直接生成行程（落库）")
    @PostMapping("/plan")
    public Result<AssistantDraftResult> draft(@AuthenticationPrincipal LoginUser user,
                                              @Valid @RequestBody IntentParseRequest request,
                                              HttpServletRequest httpRequest) {
        validateText(request);
        requireUser(user);
        long started = System.nanoTime();
        AssistantDraftResult result = assistantDraftService.draft(user.id(), request);
        int latencyMs = (int) ((System.nanoTime() - started) / 1_000_000);
        assistantLogService.record(request, result.getIntent(), user.id(),
                httpRequest.getRemoteAddr() + "|" + httpRequest.getHeader("User-Agent"), latencyMs);
        return Result.ok(result);
    }

    @Operation(summary = "分步生成草稿（SSE）：intent → draft → 结束")
    @PostMapping(value = "/plan/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter draftStream(@AuthenticationPrincipal LoginUser user,
                                  @Valid @RequestBody IntentParseRequest request) {
        validateText(request);
        requireUser(user);
        SseEmitter emitter = new SseEmitter(60_000L);
        emitter.onTimeout(emitter::complete);
        assistantDraftService.draftStream(user.id(), request, emitter);
        return emitter;
    }

    @Operation(summary = "长对话（SSE）：答疑、生成行程、按天调整")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@AuthenticationPrincipal LoginUser user, @Valid @RequestBody ChatRequest request) {
        requireUser(user);
        SseEmitter emitter = new SseEmitter(120_000L);
        emitter.onTimeout(emitter::complete);
        assistantChatService.stream(user.id(), request, emitter);
        return emitter;
    }

    @Operation(summary = "我的对话列表")
    @GetMapping("/conversations")
    public Result<List<ChatConversationVO>> conversations(@AuthenticationPrincipal LoginUser user) {
        requireUser(user);
        return Result.ok(assistantChatService.conversations(user.id()));
    }

    @Operation(summary = "查看某个对话的历史消息")
    @GetMapping("/conversations/{id}/messages")
    public Result<List<ChatMessageVO>> messages(@AuthenticationPrincipal LoginUser user,
                                                @PathVariable("id") Long id) {
        requireUser(user);
        return Result.ok(assistantChatService.messages(user.id(), id));
    }

    @Operation(summary = "删除对话")
    @DeleteMapping("/conversations/{id}")
    public Result<Void> deleteConversation(@AuthenticationPrincipal LoginUser user,
                                           @PathVariable("id") Long id) {
        requireUser(user);
        assistantChatService.delete(user.id(), id);
        return Result.ok(null);
    }

    private static void validateText(IntentParseRequest request) {
        if (request.getText() == null || request.getText().isBlank() || request.getText().length() > 500) {
            throw new BizException(ErrorCode.ASSISTANT_INPUT_INVALID);
        }
    }

    private static void requireUser(LoginUser user) {
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    @Operation(summary = "在行程内执行对话调整（重规划需确认且不覆盖原行程）")
    @PostMapping("/itinerary/adjust")
    public Result<ItineraryAdjustResult> adjustItinerary(
            @AuthenticationPrincipal LoginUser user,
            @Valid @RequestBody ItineraryAdjustRequest request) {
        return Result.ok(itineraryAdjustmentService.adjust(user.id(), request));
    }

    @Operation(summary = "解释行程排程依据（仅本人可查看）")
    @PostMapping("/explain")
    public Result<ExplainResult> explain(
            @AuthenticationPrincipal LoginUser user,
            @Valid @RequestBody ExplainRequest request) {
        return Result.ok(explainService.explain(user.id(), request));
    }

    @Operation(summary = "分段推送行程讲解（SSE；鉴权仍走 Authorization 头）")
    @GetMapping(value = "/explain/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter explainStream(@AuthenticationPrincipal LoginUser user,
                                    @RequestParam Long itineraryId) {
        ExplainRequest request = new ExplainRequest();
        request.setItineraryId(itineraryId);
        SseEmitter emitter = new SseEmitter(30_000L);
        emitter.onTimeout(emitter::complete);
        explainService.streamExplain(user.id(), request, emitter);
        return emitter;
    }

    @Operation(summary = "预览排程讲解（基于预览快照，不落库）")
    @GetMapping("/explain/preview")
    public Result<ExplainResult> explainPreview(@AuthenticationPrincipal LoginUser user,
                                                @RequestParam String previewId) {
        return Result.ok(explainService.explainPreview(user.id(), previewId, null));
    }

    @Operation(summary = "分段推送预览讲解（SSE；预览需未保存且未过期）")
    @GetMapping(value = "/explain/preview/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter explainPreviewStream(@AuthenticationPrincipal LoginUser user,
                                           @RequestParam String previewId) {
        SseEmitter emitter = new SseEmitter(30_000L);
        emitter.onTimeout(emitter::complete);
        explainService.streamPreviewExplain(user.id(), previewId, emitter);
        return emitter;
    }
}
