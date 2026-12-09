package com.travel.assistant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.client.LlmClient;
import com.travel.assistant.dto.AssistantDraftResult;
import com.travel.assistant.dto.ChatCard;
import com.travel.assistant.dto.ChatConversationVO;
import com.travel.assistant.dto.ChatMessageVO;
import com.travel.assistant.dto.ChatRequest;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.ItineraryAdjustRequest;
import com.travel.assistant.dto.ItineraryAdjustResult;
import com.travel.assistant.entity.AssistantConversation;
import com.travel.assistant.entity.AssistantMessage;
import com.travel.assistant.mapper.AssistantConversationMapper;
import com.travel.assistant.mapper.AssistantMessageMapper;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.config.AssistantProperties;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.dto.ItineraryVO;
import com.travel.itinerary.dto.PlanDay;
import com.travel.itinerary.dto.PlanItem;
import com.travel.itinerary.dto.PlanSummary;
import com.travel.itinerary.service.ItineraryService;
import com.travel.poi.entity.Poi;
import com.travel.poi.mapper.PoiMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 长上下文对话入口：每轮先落消息，再判断是答疑、生成、按天调整还是重排。
 * <p>
 * 生成/调整复用既有能力，模型只负责口语化回答；没有数据支撑的内容不编造。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantChatService {

    private static final int CONTEXT_MESSAGES = 12;
    private static final int HISTORY_LIMIT = 200;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private static final Pattern REGENERATE = Pattern.compile(".*(换一版|再来一版|重新生成|重新排|重新安排).*");
    private static final Pattern PLAN_WORDS = Pattern.compile(
            ".*(生成|排一版|排个|给我排|帮我安排|安排一|规划|[0-9一二两三四五六七八九十]+天|一日游|两日游|三日游|去杭州|来杭州).*");
    private static final Pattern QUESTION = Pattern.compile(
            ".*(吗|呢|？|\\?|什么|怎么|为什么|多少|哪些|推荐|介绍|值得|能不能|可不可以).*");
    private static final Pattern PARAM_CHANGE = Pattern.compile(
            ".*(预算|天数|改成|换成|加个|多个|加点|少去|去掉|不要|别去|别安排|太赶|太松|太满).*");
    private static final Pattern RECOMMEND = Pattern.compile(
            ".*(随机|随便|推荐|看心情|你决定|不知道.*(玩|去哪|干什么)|有什么好玩|来点).*");
    private static final Pattern PLAN_ACTION = Pattern.compile(
            ".*(安排|排一版|排个|规划|行程|几天|一日游|两日游|三日游).*");
    private static final Pattern CONFIRM = Pattern.compile(
            "^(确认|确定|执行|删吧|好的|好|可以|行|嗯|ok)(删除|删掉|执行|吧|就行|没问题)*[。.!！\\s]*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CANCEL = Pattern.compile("^(取消|算了|不要|不用|先不|先别)$");
    /** 已绑定行程时，识别为“想修改”的动词，避免又生成一版草稿 */
    private static final Pattern EDIT_INTENT = Pattern.compile("(?:删|去掉|增加|加点|换|改成|调整)");
    private static final String PENDING_PREFIX = "assistant:pending:";
    private static final Duration PENDING_TTL = Duration.ofMinutes(5);
    private static final List<String> RECOMMEND_CATEGORIES =
            List.of("风景名胜", "科教文化服务", "餐饮服务", "购物服务");
    /** 高分但不像旅游点位的名称，随机推荐时跳过 */
    private static final List<String> RECOMMEND_NOISE =
            List.of("金融街区", "产业园", "写字楼", "公寓", "小区", "停车场", "加油站", "收费站", "营业厅", "支行");

    private static final String SYSTEM_PROMPT = """
            你是「杭州旅行助手」，只负责杭州及周边，说话自然、简短、像真人。
            规则：
            1. 先直接回答，再给一个可执行建议；不超过 180 字。
            2. 只使用对话里给出的信息和大众常识；票价、预约、营业时间等实时信息不确定时，明确说「以官方为准」，不要编造。
            3. 用户若要排行程或改行程，不要自己编景点清单，简短回一句并沿用系统生成的行程卡片。
            4. 超出杭州范围或没有数据时直说，不要硬答。
            """;

    private final AssistantConversationMapper conversationMapper;
    private final AssistantMessageMapper messageMapper;
    private final AssistantDraftService draftService;
    private final ItineraryAdjustmentService adjustmentService;
    private final ItineraryService itineraryService;
    private final PoiMapper poiMapper;
    private final LlmClient llmClient;
    private final AssistantProperties properties;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;

    @Async
    public void stream(Long userId, ChatRequest request, SseEmitter emitter) {
        try {
            AssistantConversation conversation = ensureConversation(userId, request);
            bindItinerary(userId, conversation, request.getItineraryId());
            send(emitter, "meta", Map.of("conversationId", conversation.getId()));
            String text = request.getText().trim();
            saveMessage(conversation.getId(), "user", "text", text, null);
            conversation.setLastMessageAt(LocalDateTime.now());
            conversationMapper.updateById(conversation);

            ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse(text);
            String pending = pendingText(conversation.getId());
            if (pending != null && CONFIRM.matcher(text).matches()
                    && conversation.getActiveItineraryId() != null) {
                clearPending(conversation.getId());
                applyPending(userId, conversation, pending, emitter);
            } else if (pending != null && CANCEL.matcher(text).matches()) {
                clearPending(conversation.getId());
                reply(conversation, "好的，已取消这次调整。", emitter);
            } else {
                if (pending != null) {
                    clearPending(conversation.getId());
                }
                if (REGENERATE.matcher(text).find()) {
                    regenerate(userId, conversation, request.getLng(), request.getLat(), emitter);
                } else if (command != null
                        && command.action() == ItineraryAdjustmentService.Action.REMOVE_POINTS
                        && conversation.getActiveItineraryId() != null) {
                    previewRemoval(userId, conversation, text, emitter);
                } else if (command != null && command.action() == ItineraryAdjustmentService.Action.RELAX_DAY) {
                    relax(userId, conversation, text, emitter);
                } else if (command != null && conversation.getActiveItineraryId() != null) {
                    if (command.action() == ItineraryAdjustmentService.Action.REPLAN) {
                        reply(conversation, "住宿整体重排会生成一版新行程：可以点「重新规划」选价格优先，或回「换一版」按经济档重排。", emitter);
                    } else {
                        relax(userId, conversation, text, emitter);
                    }
                } else if (conversation.getActiveItineraryId() != null
                        && EDIT_INTENT.matcher(text).find() && !PLAN_ACTION.matcher(text).find()) {
                    reply(conversation, "我可以直接改这份行程：例如「第二天删掉两个点位」「锁定 123」「取消必去 123」「把 123 换成 456」。", emitter);
                } else if (RECOMMEND.matcher(text).find() && !PLAN_ACTION.matcher(text).find()) {
                    recommend(conversation, emitter);
                } else if (shouldPlan(conversation, text)) {
                    plan(userId, conversation, mergeWithLast(conversation, text), request.getLng(), request.getLat(), emitter);
                } else {
                    answer(userId, conversation, text, emitter);
                }
            }
            send(emitter, "done", Map.of("conversationId", conversation.getId()));
        } catch (Exception e) {
            log.warn("对话处理失败：{}", e.getClass().getSimpleName());
            send(emitter, "error", Map.of("message",
                    e.getMessage() == null || e.getMessage().isBlank() ? "处理失败，请稍后重试" : e.getMessage()));
        } finally {
            emitter.complete();
        }
    }

    public List<ChatConversationVO> conversations(Long userId) {
        List<AssistantConversation> list = conversationMapper.selectList(new LambdaQueryWrapper<AssistantConversation>()
                .eq(AssistantConversation::getUserId, userId)
                .orderByDesc(AssistantConversation::getLastMessageAt)
                .last("limit 30"));
        List<ChatConversationVO> result = new ArrayList<>();
        for (AssistantConversation conversation : list) {
            ChatConversationVO vo = new ChatConversationVO();
            vo.setId(conversation.getId());
            vo.setTitle(conversation.getTitle());
            vo.setActiveItineraryId(conversation.getActiveItineraryId());
            vo.setLastMessageAt(conversation.getLastMessageAt());
            AssistantMessage last = lastMessage(conversation.getId());
            if (last != null) {
                vo.setPreview(trim(last.getContent(), 40));
            }
            result.add(vo);
        }
        return result;
    }

    public List<ChatMessageVO> messages(Long userId, Long conversationId) {
        requireOwned(userId, conversationId);
        List<AssistantMessage> list = messageMapper.selectList(new LambdaQueryWrapper<AssistantMessage>()
                .eq(AssistantMessage::getConversationId, conversationId)
                .orderByAsc(AssistantMessage::getId)
                .last("limit " + HISTORY_LIMIT));
        List<ChatMessageVO> result = new ArrayList<>();
        for (AssistantMessage message : list) {
            ChatMessageVO vo = new ChatMessageVO();
            vo.setId(message.getId());
            vo.setRole(message.getRole());
            vo.setType(message.getType());
            vo.setContent(message.getContent());
            vo.setPayload(readPayload(message.getPayloadJson()));
            vo.setCreatedAt(message.getCreatedAt());
            result.add(vo);
        }
        return result;
    }

    public void delete(Long userId, Long conversationId) {
        requireOwned(userId, conversationId);
        messageMapper.delete(new LambdaQueryWrapper<AssistantMessage>()
                .eq(AssistantMessage::getConversationId, conversationId));
        conversationMapper.deleteById(conversationId);
    }

    private boolean shouldPlan(AssistantConversation conversation, String text) {
        boolean question = QUESTION.matcher(text).find();
        boolean planWords = PLAN_WORDS.matcher(text).find();
        if (conversation.getActiveItineraryId() == null) {
            return !question || planWords;
        }
        if (planWords && !question) return true;
        // 「预算改成1000」「加个博物馆」这类参数变化：沿用上一版需求整体重排
        return !question && PARAM_CHANGE.matcher(text).find();
    }

    private String mergeWithLast(AssistantConversation conversation, String text) {
        String last = lastPlanText(conversation);
        if (last == null || last.isBlank() || last.equals(text)) return text;
        // 已经是「上一版需求 + 本次修改」时不再重复拼接
        return text.startsWith(last) ? text : last + "，" + text;
    }

    private void plan(Long userId, AssistantConversation conversation, String text,
                      BigDecimal lng, BigDecimal lat, SseEmitter emitter) throws Exception {
        send(emitter, "stage", Map.of("text", "正在理解需求…"));
        IntentParseRequest parseRequest = new IntentParseRequest();
        parseRequest.setText(text);
        parseRequest.setLng(lng);
        parseRequest.setLat(lat);
        send(emitter, "stage", Map.of("text", "正在编排路线…"));
        AssistantDraftResult draft = draftService.draft(userId, parseRequest);
        IntentResult intent = draft.getIntent();
        if (draft.getDraft() == null) {
            String reply = outOfScopeReply(intent);
            saveMessage(conversation.getId(), "assistant", "text", reply, null);
            streamText(reply, emitter);
            send(emitter, "stage", Map.of("text", ""));
            return;
        }
        Long oldId = conversation.getActiveItineraryId();
        Long newId = draft.getDraft().getId();
        if (oldId != null && !oldId.equals(newId)) {
            try {
                itineraryService.delete(userId, oldId);
            } catch (Exception e) {
                log.warn("清理旧草稿失败：{}", e.getMessage());
            }
        }
        ChatCard card = toCard(draft);
        conversation.setActiveItineraryId(newId);
        conversation.setStateJson(writeState(text));
        conversation.setLastMessageAt(LocalDateTime.now());
        conversationMapper.updateById(conversation);

        String intro = oldId == null ? "好，先给你排了一版：" : "已按新要求重排了一版：";
        saveMessage(conversation.getId(), "assistant", "card", intro, card);
        send(emitter, "delta", Map.of("text", intro));
        send(emitter, "card", card);
        send(emitter, "stage", Map.of("text", ""));
    }

    private void regenerate(Long userId, AssistantConversation conversation,
                            BigDecimal lng, BigDecimal lat, SseEmitter emitter) throws Exception {
        String last = lastPlanText(conversation);
        if (last == null || last.isBlank()) {
            reply(conversation, "还没生成过行程。直接说需求就行，比如「带爸妈玩两天，别爬山」。", emitter);
            return;
        }
        plan(userId, conversation, last, lng, lat, emitter);
    }

    /** 删除类指令先预览：列出将删点位并等待用户回复「确认」 */
    private void previewRemoval(Long userId, AssistantConversation conversation, String text,
                                SseEmitter emitter) throws Exception {
        if (conversation.getActiveItineraryId() == null) {
            reply(conversation, "先在对话里生成一版行程，我才能帮你调整。", emitter);
            return;
        }
        send(emitter, "stage", Map.of("text", "正在核对可删除的点位…"));
        try {
            ItineraryAdjustRequest request = new ItineraryAdjustRequest();
            request.setItineraryId(conversation.getActiveItineraryId());
            request.setText(text);
            request.setConfirmed(false);
            ItineraryAdjustResult result = adjustmentService.adjust(userId, request);
            String message = result.getMessage();
            saveMessage(conversation.getId(), "assistant", "text", message, null);
            streamText(message, emitter);
            savePending(conversation.getId(), text);
        } catch (BizException e) {
            reply(conversation, e.getMessage(), emitter);
        } finally {
            send(emitter, "stage", Map.of("text", ""));
        }
    }

    /** 用户回复「确认」后执行预览过的调整 */
    private void applyPending(Long userId, AssistantConversation conversation, String text,
                              SseEmitter emitter) throws Exception {
        send(emitter, "stage", Map.of("text", "正在调整行程…"));
        try {
            ItineraryAdjustRequest request = new ItineraryAdjustRequest();
            request.setItineraryId(conversation.getActiveItineraryId());
            request.setText(text);
            request.setConfirmed(true);
            ItineraryAdjustResult result = adjustmentService.adjust(userId, request);
            ChatCard card = toCard(result.getDetail());
            String message = result.getMessage();
            saveMessage(conversation.getId(), "assistant", "card", message, card);
            send(emitter, "delta", Map.of("text", message));
            send(emitter, "card", card);
        } catch (BizException e) {
            reply(conversation, e.getMessage(), emitter);
        } finally {
            send(emitter, "stage", Map.of("text", ""));
        }
    }

    private String pendingKey(Long conversationId) {
        return PENDING_PREFIX + conversationId;
    }

    private String pendingText(Long conversationId) {
        try {
            String value = redisTemplate.opsForValue().get(pendingKey(conversationId));
            return value == null || value.isBlank() ? null : value;
        } catch (Exception e) {
            return null;
        }
    }

    private void savePending(Long conversationId, String text) {
        try {
            redisTemplate.opsForValue().set(pendingKey(conversationId), text, PENDING_TTL);
        } catch (Exception ignored) {
            // 确认态只是交互辅助，缓存不可用时退化为重新发起指令
        }
    }

    private void clearPending(Long conversationId) {
        try {
            redisTemplate.delete(pendingKey(conversationId));
        } catch (Exception ignored) {
            // 忽略缓存异常
        }
    }

    private void relax(Long userId, AssistantConversation conversation, String text, SseEmitter emitter) throws Exception {
        if (conversation.getActiveItineraryId() == null) {
            reply(conversation, "先在对话里生成一版行程，我才能帮你按天调整。", emitter);
            return;
        }
        send(emitter, "stage", Map.of("text", "正在调整行程…"));
        try {
            ItineraryAdjustRequest request = new ItineraryAdjustRequest();
            request.setItineraryId(conversation.getActiveItineraryId());
            request.setText(text);
            request.setConfirmed(true);
            ItineraryAdjustResult result = adjustmentService.adjust(userId, request);
            ChatCard card = toCard(result.getDetail());
            String message = result.getMessage();
            saveMessage(conversation.getId(), "assistant", "card", message, card);
            send(emitter, "delta", Map.of("text", message));
            send(emitter, "card", card);
        } catch (BizException e) {
            reply(conversation, e.getMessage(), emitter);
        } finally {
            send(emitter, "stage", Map.of("text", ""));
        }
    }

    private void answer(Long userId, AssistantConversation conversation, String text, SseEmitter emitter) throws Exception {
        send(emitter, "stage", Map.of("text", "正在整理回答…"));
        String reply = generateAnswer(userId, conversation, text);
        saveMessage(conversation.getId(), "assistant", "text", reply, null);
        streamText(reply, emitter);
        send(emitter, "stage", Map.of("text", ""));
    }

    /** 「随机推荐一下」这类需求：直接从本地 POI 里挑几个不同方向，别答成能力介绍 */
    private void recommend(AssistantConversation conversation, SseEmitter emitter) throws Exception {
        send(emitter, "stage", Map.of("text", "正在挑几个地方…"));
        String reply = recommendText();
        saveMessage(conversation.getId(), "assistant", "text", reply, null);
        streamText(reply, emitter);
        send(emitter, "stage", Map.of("text", ""));
    }

    private String recommendText() {
        try {
            List<Poi> candidates = poiMapper.selectList(new LambdaQueryWrapper<Poi>()
                    .eq(Poi::getStatus, 1)
                    .eq(Poi::getPlannable, 1)
                    .in(Poi::getCategoryL1, RECOMMEND_CATEGORIES)
                    .isNotNull(Poi::getRating)
                    .orderByDesc(Poi::getRating)
                    .last("limit 60"));
            if (candidates.isEmpty()) return capabilityReply();
            List<Poi> pool = new ArrayList<>(candidates);
            Collections.shuffle(pool, ThreadLocalRandom.current());
            List<Poi> picks = new ArrayList<>();
            Set<String> usedCategories = new HashSet<>();
            for (Poi poi : pool) {
                if (picks.size() >= 3) break;
                if (isRecommendNoise(poi)) continue;
                if (usedCategories.add(poi.getCategoryL1())) picks.add(poi);
            }
            for (Poi poi : pool) {
                if (picks.size() >= 3) break;
                if (isRecommendNoise(poi)) continue;
                if (!picks.contains(poi)) picks.add(poi);
            }
            StringBuilder reply = new StringBuilder("没指定偏好，我按本地高分点位随手挑了三个方向：\n");
            int index = 1;
            for (Poi poi : picks) {
                reply.append(index++).append(". ").append(poi.getName());
                if (poi.getCategoryL1() != null) reply.append(" · ").append(poi.getCategoryL1());
                if (poi.getRating() != null) {
                    reply.append(" · ").append(poi.getRating().stripTrailingZeros().toPlainString()).append(" 分");
                }
                reply.append(" —— ").append(reasonOf(poi.getCategoryL1())).append('\n');
            }
            reply.append("想按哪种感觉排？回「风景」「人文」或「吃喝」，我就按它排一版。");
            return reply.toString();
        } catch (Exception e) {
            log.warn("推荐查询失败：{}", e.getMessage());
            return capabilityReply();
        }
    }

    private boolean isRecommendNoise(Poi poi) {
        String name = poi.getName() == null ? "" : poi.getName();
        for (String word : RECOMMEND_NOISE) {
            if (name.contains(word)) return true;
        }
        return false;
    }

    private String reasonOf(String category) {
        if (category == null) return "本地人常去，节奏轻松";
        if (category.contains("风景")) return "适合慢慢走，风景稳";
        if (category.contains("科教") || category.contains("文化")) return "室内为主，带长辈或雨天也友好";
        if (category.contains("餐饮")) return "适合边逛边吃";
        if (category.contains("购物")) return "晚上热闹，适合逛吃";
        return "本地人常去，节奏轻松";
    }

    private String generateAnswer(Long userId, AssistantConversation conversation, String text) {
        if (!properties.llmConfigured()) return fallbackReply(userId, conversation, text);
        try {
            String context = buildContext(userId, conversation);
            String reply = llmClient.chat(SYSTEM_PROMPT, context + "\n用户：" + text + "\n助手：");
            return reply == null || reply.isBlank() ? fallbackReply(userId, conversation, text) : reply.trim();
        } catch (Exception e) {
            log.warn("答疑模型调用失败：{}", e.getClass().getSimpleName());
            return fallbackReply(userId, conversation, text);
        }
    }

    private String buildContext(Long userId, AssistantConversation conversation) {
        StringBuilder context = new StringBuilder();
        Long activeId = conversation.getActiveItineraryId();
        if (activeId != null) {
            try {
                ItineraryDetailVO detail = itineraryService.detail(userId, activeId);
                context.append("当前行程：").append(detail.getTitle()).append('\n');
                if (detail.getDays() != null) {
                    for (ItineraryDayVO day : detail.getDays()) {
                        List<String> names = new ArrayList<>();
                        if (day.getItems() != null) {
                            for (ItineraryItemVO item : day.getItems()) {
                                if (item.getPoiName() != null && !"meal".equals(item.getItemType())
                                        && !"lodging".equals(item.getItemType())) {
                                    names.add(item.getPoiName());
                                }
                            }
                        }
                        if (!names.isEmpty()) {
                            context.append("D").append(day.getDayIndex()).append("：")
                                    .append(String.join("、", names)).append('\n');
                        }
                    }
                }
            } catch (Exception e) {
                // 行程可能已被删除，上下文里忽略即可
            }
        }
        List<AssistantMessage> history = messageMapper.selectList(new LambdaQueryWrapper<AssistantMessage>()
                .eq(AssistantMessage::getConversationId, conversation.getId())
                .orderByDesc(AssistantMessage::getId)
                .last("limit " + CONTEXT_MESSAGES));
        Collections.reverse(history);
        if (!history.isEmpty()) {
            context.append("最近对话：\n");
            for (AssistantMessage message : history) {
                context.append("user".equals(message.getRole()) ? "用户：" : "助手：")
                        .append(trim(message.getContent(), 120)).append('\n');
            }
        }
        return context.toString();
    }

    private ChatCard toCard(AssistantDraftResult draft) {
        ChatCard card = new ChatCard();
        ItineraryVO vo = draft.getDraft();
        card.setItineraryId(vo.getId());
        card.setTitle(vo.getTitle());
        PlanSummary summary = vo.getSummary();
        if (summary != null) {
            card.setDays(summary.getDays());
            card.setNights(summary.getNights());
            card.setTotalCost(summary.getTotalCost() == null ? null : BigDecimal.valueOf(summary.getTotalCost()));
            card.setTotalTravelMinutes(summary.getTotalTravelMinutes());
            card.setTotalPois(summary.getTotalPois());
            card.setFeasible(summary.getFeasible());
            card.setReason(summary.getReason());
        }
        IntentResult intent = draft.getIntent();
        if (intent != null) {
            card.setUnderstood(intent.getUnderstood());
            card.setWarnings(intent.getWarnings() == null ? List.of() : intent.getWarnings());
        }
        card.setAssumptions(draft.getAssumptions() == null ? List.of() : draft.getAssumptions());
        if (vo.getDays() != null) {
            for (PlanDay source : vo.getDays()) {
                ChatCard.Day day = new ChatCard.Day();
                day.setDayIndex(source.getDayIndex());
                day.setDate(source.getDate());
                if (source.getItems() != null) {
                    for (PlanItem item : source.getItems()) {
                        ChatCard.Item target = new ChatCard.Item();
                        target.setName(item.getName());
                        target.setArriveTime(item.getArriveTime());
                        target.setStayMinutes(item.getStayMinutes());
                        target.setItemType(item.getItemType());
                        day.getItems().add(target);
                    }
                }
                card.getDayList().add(day);
            }
        }
        return card;
    }

    private ChatCard toCard(ItineraryDetailVO detail) {
        ChatCard card = new ChatCard();
        card.setItineraryId(detail.getId());
        card.setTitle(detail.getTitle());
        card.setDays(detail.getDayCount());
        card.setNights(detail.getNights());
        card.setTotalCost(detail.getTotalCost());
        card.setTotalTravelMinutes(detail.getTotalTravelMinutes());
        card.setFeasible(true);
        int pois = 0;
        if (detail.getDays() != null) {
            for (ItineraryDayVO source : detail.getDays()) {
                ChatCard.Day day = new ChatCard.Day();
                day.setDayIndex(source.getDayIndex());
                day.setDate(source.getDate() == null ? null : source.getDate().toString());
                if (source.getItems() != null) {
                    for (ItineraryItemVO item : source.getItems()) {
                        ChatCard.Item target = new ChatCard.Item();
                        target.setName(item.getPoiName());
                        target.setArriveTime(item.getArriveTime() == null ? null : item.getArriveTime().format(TIME));
                        target.setStayMinutes(item.getStayMinutes());
                        target.setItemType(item.getItemType());
                        day.getItems().add(target);
                        if ("visit".equals(item.getItemType())) pois++;
                    }
                }
                card.getDayList().add(day);
            }
        }
        card.setTotalPois(pois);
        return card;
    }

    private void reply(AssistantConversation conversation, String text, SseEmitter emitter) throws Exception {
        String content = text == null || text.isBlank() ? "我暂时没理解，再说得具体一点？" : text;
        saveMessage(conversation.getId(), "assistant", "text", content, null);
        streamText(content, emitter);
        send(emitter, "stage", Map.of("text", ""));
    }

    private void streamText(String text, SseEmitter emitter) throws Exception {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '\n') {
                chunks.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) chunks.add(text.substring(start));
        int index = 0;
        for (String chunk : chunks) {
            send(emitter, "delta", Map.of("text", chunk));
            if (index++ < 12) {
                try {
                    Thread.sleep(35);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** 模型不可用时也尽量答得具体：能读当前行程就答行程，实时信息如实说没有。 */
    private String fallbackReply(Long userId, AssistantConversation conversation, String text) {
        if (text.matches(".*(天气|下雨|温度|冷吗|热吗).*")) {
            return "实时天气我这边看不了，行程页有天气模块可以查；如果下雨，我可以把室内点位优先排。";
        }
        if (text.matches(".*(预约|门票|开放|营业|几点|票价).*")) {
            return "票价、预约和开放时间我这边没有实时数据，建议以官方渠道为准。行程里的顺序和节奏我可以帮你调。";
        }
        Long activeId = conversation.getActiveItineraryId();
        if (activeId != null) {
            try {
                ItineraryDetailVO detail = itineraryService.detail(userId, activeId);
                int day = parseDay(text);
                if (day > 0 && detail.getDays() != null) {
                    for (ItineraryDayVO item : detail.getDays()) {
                        if (item.getDayIndex() != null && item.getDayIndex() == day) {
                            List<String> names = new ArrayList<>();
                            for (ItineraryItemVO poi : item.getItems()) {
                                if ("visit".equals(poi.getItemType())) names.add(poi.getPoiName());
                            }
                            if (!names.isEmpty()) {
                                return "第 " + day + " 天安排的是：" + String.join(" → ", names)
                                        + "。需要我把这天放松一点吗？";
                            }
                        }
                    }
                }
                if (text.matches(".*(预算|花费|多少钱|费用).*") && detail.getTotalCost() != null) {
                    return "这版行程预估总花费 ¥" + detail.getTotalCost().stripTrailingZeros().toPlainString()
                            + "，不含往返大交通。需要我按更低预算重排一版吗？";
                }
            } catch (Exception e) {
                // 行程被删除或读取失败时退回通用回答
            }
        }
        return "我现在主要帮你做杭州的行程和答疑。可以直接说「带爸妈玩两天，别爬山」让我排一版，"
                + "也可以问「第二天怎么安排」。票价、预约和营业时间请以官方为准。";
    }

    private String capabilityReply() {
        return "我现在主要帮你做杭州的行程和答疑。可以直接说「带爸妈玩两天，别爬山」让我排一版，"
                + "也可以问「第二天怎么安排」。票价、预约和营业时间请以官方为准。";
    }

    private int parseDay(String text) {
        Matcher matcher = Pattern.compile("第([0-9]+|[一二两三四五六七八九十])天").matcher(text);
        if (!matcher.find()) return -1;
        String raw = matcher.group(1);
        if (raw.matches("\\d+")) return Integer.parseInt(raw);
        if ("两".equals(raw)) return 2;
        int index = "零一二三四五六七八九十".indexOf(raw);
        return index > 0 ? index : -1;
    }

    private String outOfScopeReply(IntentResult intent) {
        StringBuilder reply = new StringBuilder();
        if (intent != null && intent.getUnderstood() != null && !intent.getUnderstood().isBlank()) {
            reply.append(intent.getUnderstood());
        } else {
            reply.append("目前只支持杭州及周边，换个目的地我就排不了啦。");
        }
        if (intent != null && intent.getWarnings() != null) {
            for (String warning : intent.getWarnings()) {
                if (!reply.toString().contains(warning)) reply.append('\n').append(warning);
            }
        }
        return reply.toString();
    }

    /** 详情页打开助手时把会话挂到当前行程上，后续指令直接作用在这份行程 */
    private void bindItinerary(Long userId, AssistantConversation conversation, Long itineraryId) {
        if (itineraryId == null || itineraryId.equals(conversation.getActiveItineraryId())) return;
        // detail 统一校验归属，避免把别人的行程挂到会话上
        itineraryService.detail(userId, itineraryId);
        conversation.setActiveItineraryId(itineraryId);
        conversationMapper.updateById(conversation);
    }

    private AssistantConversation ensureConversation(Long userId, ChatRequest request) {
        if (request.getConversationId() == null) {
            AssistantConversation conversation = new AssistantConversation();
            conversation.setUserId(userId);
            conversation.setTitle(trim(request.getText(), 20));
            conversation.setLastMessageAt(LocalDateTime.now());
            conversationMapper.insert(conversation);
            return conversation;
        }
        return requireOwned(userId, request.getConversationId());
    }

    private AssistantConversation requireOwned(Long userId, Long conversationId) {
        AssistantConversation conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !userId.equals(conversation.getUserId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "会话不存在或无权访问");
        }
        return conversation;
    }

    private AssistantMessage lastMessage(Long conversationId) {
        List<AssistantMessage> list = messageMapper.selectList(new LambdaQueryWrapper<AssistantMessage>()
                .eq(AssistantMessage::getConversationId, conversationId)
                .orderByDesc(AssistantMessage::getId)
                .last("limit 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private void saveMessage(Long conversationId, String role, String type, String content, Object payload) {
        AssistantMessage message = new AssistantMessage();
        message.setConversationId(conversationId);
        message.setRole(role);
        message.setType(type);
        message.setContent(content);
        if (payload != null) {
            try {
                message.setPayloadJson(objectMapper.writeValueAsString(payload));
            } catch (Exception e) {
                log.warn("消息卡片序列化失败：{}", e.getMessage());
            }
        }
        messageMapper.insert(message);
    }

    private Object readPayload(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return null;
        }
    }

    private String lastPlanText(AssistantConversation conversation) {
        if (conversation.getStateJson() == null || conversation.getStateJson().isBlank()) return null;
        try {
            JsonNode node = objectMapper.readTree(conversation.getStateJson());
            JsonNode value = node.path("lastPlanText");
            return value.isTextual() ? value.asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String writeState(String lastPlanText) {
        Map<String, Object> state = new HashMap<>();
        state.put("lastPlanText", lastPlanText);
        try {
            return objectMapper.writeValueAsString(state);
        } catch (Exception e) {
            return null;
        }
    }

    private static String trim(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (Exception ignored) {
            // 客户端断开后不再继续推送
        }
    }
}
