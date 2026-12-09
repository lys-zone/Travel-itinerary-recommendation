package com.travel.assistant.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.dto.AssistantPendingChoice;
import com.travel.assistant.dto.ItineraryAdjustRequest;
import com.travel.assistant.dto.ItineraryAdjustResult;
import com.travel.common.BizException;
import com.travel.common.ErrorCode;
import com.travel.itinerary.dto.DayRelaxResult;
import com.travel.itinerary.dto.AddItemRequest;
import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.LodgingTimeRequest;
import com.travel.itinerary.dto.TravelModeRequest;
import com.travel.itinerary.dto.UpdateStayRequest;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import com.travel.itinerary.dto.LockItemRequest;
import com.travel.itinerary.dto.ReplaceItemRequest;
import com.travel.itinerary.service.ItineraryService;
import com.travel.poi.entity.Poi;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 行程内规则对话：只复用已有编辑能力，不调用模型生成 ID 或事实。 */
@Service
public class ItineraryAdjustmentService {

    private static final Pattern RELAX_DAY = Pattern.compile("第([一二两三四五六七八九十两0-9]+)天[^。；;]{0,12}(?:太赶|太累|太紧|放松|轻松|少安排)");
    private static final Pattern REMOVE_DAY_POINTS = Pattern.compile(
            "第([一二两三四五六七八九十0-9]+)天[^。；;]{0,10}?(?:删掉|删除|删去|去掉|减少|减掉)\\s*(?:掉|去)?\\s*([一二两三四五六七八九十0-9]+)?\\s*个?\\s*(?:点|点位|景点|地方)?");
    private static final Pattern REMOVE_POINTS_DAY = Pattern.compile(
            "(?:删掉|删除|删去|去掉|减少|减掉)\\s*第([一二两三四五六七八九十0-9]+)天[^。；;]{0,8}?([一二两三四五六七八九十0-9]+)?\\s*个?\\s*(?:点|点位|景点|地方)?");
    /** 「第二天的景点太多了，帮我删掉两个」：先展开成标准的按数量删点指令 */
    private static final Pattern VAGUE_REMOVE = Pattern.compile(
            "^第([一二两三四五六七八九十两0-9]+)天[^。；;]{0,10}?(?:太多|太满|太挤)[^。；;]{0,10}?"
                    + "(?:帮我|请|麻烦)?\\s*(?:删掉|删除|去掉|减掉|减少)\\s*"
                    + "([一二两三四五六七八九十两0-9]+)?\\s*个?\\s*(?:景点|点位|点|地方)?$");
    private static final Pattern CHEAP_LODGING = Pattern.compile("(?:酒店|住宿)[^。；;]{0,8}(?:便宜|经济|省钱)|(?:换|换一家)[^。；;]{0,8}(?:便宜|经济)[^。；;]{0,4}(?:酒店|住宿)");
    private static final Pattern REPLACE = Pattern.compile("(?:把|将)?\\s*(?:条目|站点)?\\s*(\\d+)\\s*(?:换|替换)(?:成|为|到)?\\s*(\\d+)");
    /** 「把西湖换成灵隐寺」「灵隐寺替换为西湖」 */
    private static final Pattern REPLACE_BY_NAME = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:替换成|替换为|换成|换为)\\s*(.+?)(?:了|吧|呢)?$");
    private static final Pattern LOCK = Pattern.compile("(取消锁定|取消必去|解锁|不必去|锁定|必去)\\s*(?:条目|站点)?\\s*(\\d+)");
    /** 名称形式的必去/取消必去：「西湖必去」「把灵隐寺设为必去」「取消西湖必去」 */
    private static final Pattern UNLOCK_NAME_PREFIX = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:取消|解除)\\s*(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:的)?\\s*(?:必去|锁定)?$");
    private static final Pattern UNLOCK_NAME_SUFFIX = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:取消必去|取消锁定|解锁|不必去)$");
    private static final Pattern LOCK_NAME_PREFIX = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:必去|锁定|设为必去|设成必去)\\s*(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+)$");
    private static final Pattern LOCK_NAME_SUFFIX = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:设为必去|设成必去|标记为必去|标为必去|设为锁定|必去|锁定)$");
    /** 「在灵隐寺后面加楼外楼」「第三天在灵隐寺后加楼外楼」 */
    private static final Pattern ADD_AFTER = Pattern.compile(
            "^(?:(?:在|从)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:后面|之后|后)\\s*(?:加|添加|增加|安排|插入|放)\\s*(?:个|一个|一下)?\\s*(.+?)(?:了|吧|呢)?$");
    /** 「第二天加个西湖」「加一个楼外楼」 */
    private static final Pattern ADD_DAY = Pattern.compile(
            "^(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:加|添加|增加|安排|插入|放)\\s*(?:个|一个|一下)?\\s*(.+?)(?:了|吧|呢)?$");
    /** 「西湖玩90分钟」「把西湖改成停留60分钟」 */
    private static final Pattern STAY_TIME = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:玩|停留|待|逛|游览|游|改成|改为|设为|调整为)?\\s*(?:停留|玩|逛|待)?\\s*(\\d+(?:\\.\\d+)?|[一二两三四五六七八九十]+)\\s*(分钟|分|min|小时|个小时|钟头)$");
    /** 「把到西湖这段改成骑行」「西湖这段改骑行」 */
    private static final Pattern TRAVEL_ITEM = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:去|到|从)?\\s*(.+?)\\s*(?:这段|那一段|段)?\\s*(?:的)?\\s*(?:交通|路程|路段)?\\s*(?:改成|改为|换成|换为|用|坐|打|改)\\s*(步行|骑行|骑车|打车|出租车|滴滴|公交|地铁|公共交通|自驾|开车)$");
    /** 「第二天打车」「第二天全程自驾」 */
    private static final Pattern TRAVEL_DAY = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(?:全程|全天|都|所有路段|所有交通|交通)?\\s*(?:改成|改为|换成|用|坐|打)?\\s*(步行|骑行|骑车|打车|出租车|滴滴|公交|地铁|公共交通|自驾|开车)$");
    /** 「酒店18点入住」「把住宿入住时间改成18:30」 */
    private static final Pattern LODGING_TIME = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(?:住宿|酒店|宾馆)?\\s*(?:入住时间|入住)?\\s*(?:改成|改为|调到|调整为|设为|定在|到)?\\s*(\\d{1,2})\\s*(?:点|:)\\s*(\\d{1,2})?\\s*分?\\s*(?:入住)?$");
    /** 「加一天」「再加一天」 */
    private static final Pattern ADD_DAY_ACTION = Pattern.compile(
            "^(?:再|帮我|给我)?\\s*(?:加|添加|增加|追加|安排)\\s*(?:上)?\\s*([一二两三四五六七八九十两0-9]+)?\\s*天(?:行程)?$");
    /** 「删掉第三天」「去掉最后一天」 */
    private static final Pattern REMOVE_DAY_VERB_FIRST = Pattern.compile(
            "^(?:删掉|删除|删了|去掉|移除|取消)\\s*(?:第([一二两三四五六七八九十两0-9]+)天|最后一天|最后1天)$");
    /** 「第三天不要了」「把第三天删掉」 */
    private static final Pattern REMOVE_DAY_SUFFIX = Pattern.compile(
            "^(?:把|将)?\\s*(?:第([一二两三四五六七八九十两0-9]+)天|最后一天|最后1天)\\s*(?:删掉|删除|删了|去掉|不要了|取消)$");
    /** 「把西湖挪到第二天」「把第1天的西湖移到第2天」 */
    private static final Pattern MOVE_ITEM = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:挪到|移到|放到|调到|挪至|移至|挪去|移去)\\s*第([一二两三四五六七八九十两0-9]+)天$");
    /** 「第二个」「最后一个」「第三个餐厅」「最后一个景点」等顺序位置；不参与名称匹配 */
    private static final Pattern POSITION_NAME = Pattern.compile(
            "^(?:第([一二两三四五六七八九十两0-9]+)个|最后(?:一)?个|末尾(?:那)?个|结尾那个)\\s*(景点|景区|餐厅|餐饮|饭店|吃饭|美食|住宿|酒店)?$");
    /** 条件批量删除：「删掉所有餐饮」「把所有景点删掉」 */
    private static final Pattern BATCH_REMOVE_VERB_FIRST = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天\\s*(?:的)?\\s*)?(?:删掉|删除|删去|去掉|移除)\\s*(?:所有|全部|全部的|所有的)\\s*(餐饮|餐厅|美食|吃饭|景点|景区)(?:了|吧)?$");
    private static final Pattern BATCH_REMOVE_SUFFIX = Pattern.compile(
            "^(?:(?:把|将)\\s*)?(?:第([一二两三四五六七八九十两0-9]+)天\\s*(?:的)?\\s*)?(?:所有|全部|全部的|所有的)\\s*(餐饮|餐厅|美食|吃饭|景点|景区)\\s*(?:删掉|删除|删去|去掉|移除)(?:了|吧)?$");
    /** 「把西湖删了」「将第二天的灵隐寺去掉」 */
    private static final Pattern DELETE_BY_VERB_FIRST = Pattern.compile(
            "(?:把|将)\\s*(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:删掉|删除|删了|删去|去掉|移除)");
    /** 「删掉第二天的西湖」「去掉灵隐寺」 */
    private static final Pattern DELETE_BY_VERB_LAST = Pattern.compile(
            "(?:删掉|删除|删去|去掉|移除)\\s*(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)(?:了|吧|呢)?$");
    /** 「西湖删了」「西湖不要了」 */
    private static final Pattern DELETE_SUBJECT_FIRST = Pattern.compile(
            "^(?:第([一二两三四五六七八九十两0-9]+)天)?\\s*(?:的)?\\s*(.+?)\\s*(?:删了|删除|删掉|不要了|不用去了|去掉吧)$");
    /** 数量表达式不能当成名称 */
    private static final Pattern COUNT_ONLY_NAME = Pattern.compile(
            "^(?:[一二两三四五六七八九十两0-9]+\\s*个?\\s*)?(?:点|点位|景点|地方|条目|站点)$|^[一二两三四五六七八九十两0-9]+个?$|最后一个点");

    /** 纯数字表示回复候选序号 */
    private static final Pattern PURE_INDEX = Pattern.compile("^\\s*(\\d{1,2})\\s*$");
    /** 候选过多时翻到下一批 */
    private static final Pattern PURE_NEXT_CHOICES = Pattern.compile(
            "^(?:换一批|下一批|下一页|更多|更多候选|其他候选)$");
    /** 单页最多展示的候选数 */
    private static final int CHOICE_PAGE_SIZE = 8;
    /** 一句话多个动作的分隔符（normalize 后中文标点已转成英文） */
    private static final Pattern SEGMENT_SPLIT = Pattern.compile("[,、;]|然后|接着|之后|同时|并且|另外|再看|再查");
    private static final Pattern DAY_PATTERN = Pattern.compile("第?([一二两三四五六七八九十两0-9]+)天");
    private static final Pattern LOCATE_HINT = Pattern.compile(
            "在哪|哪儿|哪里|哪天|第几天|什么时候|什么时间|几点|有哪些|有什么|列出|列一下|看看|查一下|查询|位置|是什么");
    private static final Pattern ACTION_HINT = Pattern.compile(
            "删|去掉|移除|换|替换|加|必去|锁定|取消|放松|轻松|便宜|重规划|规划");
    /** 出现这些词说明不是单纯的地点名称，避免把「太赶了」当成景点 */
    private static final Pattern NOT_A_NAME = Pattern.compile(
            "太赶|太累|太紧|赶|累|放松|轻松|开心|舒服|无聊|便宜|贵|安排|预算|规划");
    private static final Set<String> MULTI_CONFIRM_ACTIONS = Set.of(
            "RELAX_DAY", "REMOVE_POINTS", "REMOVE_TYPE", "DELETE", "REMOVE_DAY_ACTION");

    private static final String PENDING_PREFIX = "assistant:adjust:pending:";
    private static final Duration PENDING_TTL = Duration.ofMinutes(5);
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private final ItineraryService itineraryService;
    private final ItineraryItemResolver itemResolver;
    private final PoiNameResolver poiNameResolver;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;

    public ItineraryAdjustmentService(ItineraryService itineraryService,
                                      ItineraryItemResolver itemResolver,
                                      PoiNameResolver poiNameResolver,
                                      ObjectMapper objectMapper,
                                      StringRedisTemplate redisTemplate) {
        this.itineraryService = itineraryService;
        this.itemResolver = itemResolver;
        this.poiNameResolver = poiNameResolver;
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
    }

    public ItineraryAdjustResult adjust(Long userId, ItineraryAdjustRequest request) {
        if (request.getText() == null || request.getText().isBlank() || request.getText().length() > 200) {
            throw new BizException(ErrorCode.ASSISTANT_INPUT_INVALID, "请输入 1~200 字的行程调整指令");
        }
        String rawText = request.getText().trim();
        // 一次请求内的多个写操作合并为一步撤销；中途失败则回滚已执行部分
        itineraryService.beginUndoBatch(rawText);
        boolean committed = false;
        try {
            ItineraryAdjustResult result = runAdjust(userId, request, rawText);
            itineraryService.commitUndoBatch(userId, request.getItineraryId());
            committed = true;
            // 合并撤销在 commit 后才入栈，重新取一次详情让 undoCount 立即生效
            if (result.isApplied() && result.getDetail() != null) {
                result.setDetail(itineraryService.detail(userId, request.getItineraryId()));
                appendAppliedWarnings(result);
            }
            // 候选超过一页时统一补充翻页提示
            if (result.isRequiresChoice() && result.isHasMoreChoices()
                    && result.getMessage() != null && !result.getMessage().contains("换一批")) {
                result.setMessage(result.getMessage() + " 候选较多，可说「换一批」查看下一页。");
            }
            return result;
        } finally {
            if (!committed) {
                itineraryService.rollbackUndoBatch(userId, request.getItineraryId());
            }
        }
    }

    /** 加点/改停留/改交通后补充超时与预算提醒，不阻断操作 */
    private void appendAppliedWarnings(ItineraryAdjustResult result) {
        ItineraryDetailVO detail = result.getDetail();
        Object rawEnd = detail.getParams() == null ? null : detail.getParams().get("dayEnd");
        String dayEnd = rawEnd == null ? null : String.valueOf(rawEnd);
        if (dayEnd != null && dayEnd.matches("\\d{2}:\\d{2}")) {
            LocalTime end = LocalTime.parse(dayEnd);
            List<ItineraryDayVO> days = detail.getDays() == null ? List.of() : detail.getDays();
            for (ItineraryDayVO day : days) {
                if (day == null || day.getItems() == null) continue;
                ItineraryItemVO last = null;
                for (ItineraryItemVO item : day.getItems()) {
                    if (item.getLeaveTime() != null) {
                        last = item;
                    }
                }
                if (last == null) continue;
                boolean crossMidnight = last.getArriveTime() != null
                        && last.getLeaveTime().isBefore(last.getArriveTime());
                if (crossMidnight || last.getLeaveTime().isAfter(end)) {
                    result.getWarnings().add(String.format("第 %d 天结束时间 %s，已超出计划 %s。",
                            day.getDayIndex(), last.getLeaveTime().format(HHMM), dayEnd));
                }
            }
        }
        if (detail.getBudgetAmount() != null && detail.getTotalCost() != null
                && detail.getTotalCost().compareTo(detail.getBudgetAmount()) > 0) {
            result.getWarnings().add(String.format("预估总费用 ¥%s 已超出预算 ¥%s。",
                    detail.getTotalCost().setScale(2, RoundingMode.HALF_UP),
                    detail.getBudgetAmount().setScale(2, RoundingMode.HALF_UP)));
        }
    }

    private ItineraryAdjustResult runAdjust(Long userId, ItineraryAdjustRequest request, String rawText) {
        // detail 统一校验行程归属，后续编辑接口也各自校验
        ItineraryDetailVO detail = itineraryService.detail(userId, request.getItineraryId());
        // 「第二天景点太多了，帮我删掉两个」先归一成按数量删点，走预览确认
        rawText = normalizeVagueRemove(rawText);

        Matcher index = PURE_INDEX.matcher(rawText);
        if (index.matches()) {
            return choosePending(userId, request.getItineraryId(), Integer.parseInt(index.group(1)), detail);
        }
        if (isNextChoices(rawText)) {
            return nextChoices(userId, request.getItineraryId(), detail);
        }

        List<String> segments = split(rawText);
        boolean confirmed = Boolean.TRUE.equals(request.getConfirmed());
        if (segments.size() == 1) {
            Command single = parse(segments.get(0));
            if (single == null) {
                throw unsupported(segments.get(0));
            }
            if (single.action != Action.LOCATE && single.action != Action.DELETE
                    && single.action != Action.REPLACE_NAME && single.action != Action.LOCK_NAME
                    && single.action != Action.ADD && single.action != Action.STAY
                    && single.action != Action.TRAVEL && single.action != Action.TRAVEL_DAY
                    && single.action != Action.LODGING_TIME && single.action != Action.ADD_DAY_ACTION
                    && single.action != Action.REMOVE_DAY_ACTION && single.action != Action.MOVE_ITEM
                    && single.action != Action.REMOVE_TYPE) {
                return adjustSingle(userId, request.getItineraryId(), single, confirmed, detail);
            }
        }

        // 多动作：含删除/删天/放松/删点时先整句确认，确认后按顺序执行；换酒店仍需单独发送
        if (segments.size() > 1) {
            boolean needsConfirm = false;
            for (String segment : segments) {
                Command command = parse(segment);
                if (command == null) throw unsupported(segment);
                if (command.action == Action.REPLAN) {
                    throw new BizException(ErrorCode.INVALID_PARAM,
                            "「换酒店/重新规划」需要单独发送，不能和其它动作同句。");
                }
                if (MULTI_CONFIRM_ACTIONS.contains(command.action.name())) needsConfirm = true;
            }
            if (needsConfirm && !confirmed) {
                ItineraryAdjustResult preview = new ItineraryAdjustResult();
                preview.setAction("MULTI");
                preview.setRequiresConfirmation(true);
                preview.setMessage(String.format(
                        "将依次执行 %d 个动作：%s。确认后开始执行，10 分钟内可撤销。",
                        segments.size(), String.join("；", segments)));
                return preview;
            }
        }
        ItineraryAdjustResult result = new ItineraryAdjustResult();
        runSegments(userId, request.getItineraryId(), segments, null, result, detail, confirmed);
        return result;
    }

    /** 是否为「换一批」这类翻页指令 */
    static boolean isNextChoices(String text) {
        return text != null && PURE_NEXT_CHOICES.matcher(text.trim()).matches();
    }

    /** 把「第二天景点太多了，帮我删掉两个」展开成「第2天删掉2个点位」 */
    static String normalizeVagueRemove(String text) {
        if (text == null) return null;
        Matcher matcher = VAGUE_REMOVE.matcher(text.trim());
        if (!matcher.matches()) return text;
        Integer day = chineseDay(matcher.group(1));
        if (day == null || day < 1) return text;
        return String.format("第%d天删掉%d个点位", day, countOf(matcher.group(2)));
    }

    static List<String> split(String rawText) {
        String text = normalizeText(rawText);
        List<String> parts = new ArrayList<>();
        for (String part : SEGMENT_SPLIT.split(text)) {
            String segment = part.trim();
            if (!segment.isEmpty()) parts.add(segment);
        }
        // 「第2天，太赶」这类被逗号切开的日期前缀，合并到下一段
        List<String> segments = new ArrayList<>();
        String dayPrefix = null;
        for (String part : parts) {
            if (part.matches("第?[一二两三四五六七八九十两0-9]+天")) {
                dayPrefix = part;
                continue;
            }
            segments.add(dayPrefix == null ? part : dayPrefix + part);
            dayPrefix = null;
        }
        // 「太赶，第2天」把天数放在句尾时，补到上一段的开头
        if (dayPrefix != null && !segments.isEmpty()) {
            int last = segments.size() - 1;
            segments.set(last, dayPrefix + segments.get(last));
        }
        if (segments.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请输入具体的行程调整指令");
        }
        return segments;
    }

    /** 中文冒号先转英文，避免被 normalize 当成逗号切开（如「18：30」） */
    private static String normalizeText(String text) {
        return RuleIntentParser.normalize(text == null ? "" : text.replace('：', ':'));
    }

    /** 顺序执行多个片段；遇到名称多义时暂存剩余片段并返回序号选择 */
    private void runSegments(Long userId, Long itineraryId, List<String> segments, Integer inheritedDay,
                             ItineraryAdjustResult result, ItineraryDetailVO detail, boolean confirmed) {
        ItineraryDetailVO current = detail;
        Integer dayContext = inheritedDay;
        for (int i = 0; i < segments.size(); i++) {
            Command command = parse(segments.get(i));
            if (command == null) throw unsupported(segments.get(i));
            if (command.dayIndex == null && dayContext != null) {
                command = command.withDay(dayContext);
            }
            if (command.dayIndex != null) dayContext = command.dayIndex;

            if (command.action == Action.LOCATE) {
                boolean listMode = command.targetName == null || command.targetName.isBlank();
                if (listMode && command.dayIndex == null) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明第几天，例如「第2天有哪些点」");
                }
                List<ItineraryItemResolver.Match> matches = locateMatches(current, command);
                if (!listMode && matches.size() > 1) {
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            command.targetName, matches, "LOCATE", null);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("LOCATE");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("LOCATE",
                        locateMessage(current, command, matches)));
                continue;
            }

            if (command.action == Action.DELETE) {
                if (command.targetName == null || command.targetName.isBlank()) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明要删除哪个点位，例如「删掉第二天的西湖」");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("DELETE",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            command.targetName, matches, "DELETE", null);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("DELETE");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要删除的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match target = matches.get(0);
                if ("lodging".equals(target.itemType())) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("DELETE",
                            String.format("「%s」是住宿，不能直接删除；可以说「换酒店」或「删除这天」。",
                                    target.poiName())));
                    continue;
                }
                if (!confirmed) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("DELETE",
                            String.format("将从行程中移除「%s」（%s）。", target.poiName(), target.position())));
                    summarize(result);
                    result.setAction("DELETE");
                    result.setRequiresConfirmation(true);
                    result.setMessage(String.format("将从行程中移除「%s」（%s），确认后执行，10 分钟内可撤销。",
                            target.poiName(), target.position()));
                    return;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("DELETE",
                        delete(userId, itineraryId, target, result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.REMOVE_TYPE) {
                String type = command.targetName;
                String label = batchTypeLabel(type);
                String scope = command.dayIndex == null ? "整份行程" : "第 " + command.dayIndex + " 天";
                List<ItineraryItemResolver.Match> all = itemResolver.list(current, command.dayIndex).stream()
                        .filter(match -> type.equals(match.itemType()))
                        .toList();
                List<ItineraryItemResolver.Match> locked = all.stream()
                        .filter(ItineraryItemResolver.Match::mustVisit)
                        .toList();
                List<ItineraryItemResolver.Match> targets = all.stream()
                        .filter(match -> !match.mustVisit())
                        .toList();
                String keptNote = locked.isEmpty() ? "" : String.format("（保留 %d 个必去点）", locked.size());
                if (targets.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_TYPE",
                            String.format("%s没有可删除的%s%s。", scope, label,
                                    locked.isEmpty() ? "" : "，" + locked.size() + " 个已设为必去并保留")));
                    continue;
                }
                if (!confirmed) {
                    List<String> names = targets.stream()
                            .map(ItineraryItemResolver.Match::poiName).distinct().toList();
                    String shown = String.join("、", names.size() > 8 ? names.subList(0, 8) : names);
                    result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_TYPE", String.format(
                            "将从%s移除 %d 个%s：%s%s%s。", scope, targets.size(), label, shown,
                            names.size() > 8 ? " 等" : "", keptNote)));
                    summarize(result);
                    result.setAction("REMOVE_TYPE");
                    result.setRequiresConfirmation(true);
                    result.setMessage(String.format("将从%s移除 %d 个%s%s，确认后执行，10 分钟内可撤销。",
                            scope, targets.size(), label, keptNote));
                    return;
                }
                int removed = 0;
                for (ItineraryItemResolver.Match target : targets) {
                    try {
                        result.setDetail(itineraryService.deleteItem(userId, itineraryId, target.itemId()));
                        removed++;
                    } catch (BizException e) {
                        result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_TYPE", e.getMessage()));
                    }
                }
                if (removed > 0) {
                    result.setApplied(true);
                    current = result.getDetail();
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_TYPE", String.format(
                        "已移除 %d 个%s%s，并重算当天费用，可撤销。", removed, label, keptNote)));
                continue;
            }

            if (command.action == Action.REPLACE_NAME) {
                if (command.targetName == null || command.targetName.isBlank()
                        || command.replacementName == null || command.replacementName.isBlank()) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明换成什么，例如「把西湖换成灵隐寺」");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            command.targetName, matches, "REPLACE", command.replacementName);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("REPLACE_NAME");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要替换的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match source = matches.get(0);
                boolean sourceLodging = "lodging".equals(source.itemType());
                List<Poi> targets = poiNameResolver.resolveCandidates(command.replacementName, sourceLodging).stream()
                        .filter(poi -> sourceLodging == "住宿服务".equals(poi.getCategoryL1()))
                        .toList();
                if (targets.isEmpty()) {
                    boolean typeMismatch = !poiNameResolver
                            .resolveCandidates(command.replacementName, !sourceLodging).isEmpty();
                    result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                            typeMismatch
                                    ? String.format("「%s」匹配到的是%s，替换时请保持类型一致。",
                                    command.replacementName, sourceLodging ? "景点/餐厅" : "住宿")
                                    : String.format("没找到「%s」，请换一个更完整的景点或餐厅名称。",
                                    command.replacementName)));
                    continue;
                }
                if (targets.size() > 1) {
                    storePendingForPoi(userId, itineraryId, segments.subList(i + 1, segments.size()),
                            dayContext, "REPLACE_POI", source.itemId(), targets, null, command.replacementName);
                    fillPoiChoices(result, targets);
                    summarize(result);
                    result.setAction("REPLACE_NAME");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个地点，请回复要换成哪一个（1~%d）。",
                            command.replacementName, targets.size(), targets.size()));
                    return;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                        replaceByPoi(userId, itineraryId, source, targets.get(0), command.replacementName, result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.LOCK_NAME) {
                if (command.targetName == null || command.targetName.isBlank()) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明哪个点位，例如「西湖必去」");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("LOCK_NAME",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    String action = Boolean.TRUE.equals(command.locked()) ? "LOCK" : "UNLOCK";
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            command.targetName, matches, action, null);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("LOCK_NAME");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要操作的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match target = matches.get(0);
                if ("lodging".equals(target.itemType())) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("LOCK_NAME",
                            String.format("「%s」是住宿，不能设为必去；可以说「%s 18点入住」或「换酒店」。",
                                    target.poiName(), target.poiName())));
                    continue;
                }
                boolean locked = Boolean.TRUE.equals(command.locked());
                if (target.mustVisit() == locked) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("LOCK_NAME",
                            locked
                                    ? String.format("「%s」已经是必去点，无需重复设置。", target.poiName())
                                    : String.format("「%s」当前不是必去点，无需重复取消。", target.poiName())));
                    continue;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("LOCK_NAME",
                        lockByName(userId, itineraryId, target, locked, result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.ADD) {
                List<Poi> resolved = poiNameResolver.resolveCandidates(command.replacementName, false);
                if (resolved.isEmpty()) {
                    boolean onlyLodging = !poiNameResolver
                            .resolveCandidates(command.replacementName, true).isEmpty();
                    result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                            onlyLodging
                                    ? "住宿暂不支持直接加点，可以用「换酒店」或「加一天」来安排。"
                                    : String.format("没找到「%s」，请换一个更完整的景点或餐厅名称。",
                                    command.replacementName)));
                    continue;
                }
                List<Poi> targets = resolved.stream()
                        .filter(candidate -> !"住宿服务".equals(candidate.getCategoryL1()))
                        .toList();
                if (targets.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                            "住宿暂不支持直接加点，可以用「换酒店」或「加一天」来安排。"));
                    continue;
                }
                if (targets.size() > 1) {
                    if (command.dayIndex == null
                            && (command.targetName == null || command.targetName.isBlank())) {
                        throw new BizException(ErrorCode.INVALID_PARAM,
                                "请说明加到第几天，例如「第二天加个西湖」");
                    }
                    storePendingForPoi(userId, itineraryId, segments.subList(i + 1, segments.size()),
                            dayContext, "ADD_POI", null, targets, command.targetName, command.replacementName);
                    fillPoiChoices(result, targets);
                    summarize(result);
                    result.setAction("ADD");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个地点，请回复要加哪一个（1~%d）。",
                            command.replacementName, targets.size(), targets.size()));
                    return;
                }
                Poi poi = targets.get(0);
                Integer day = command.dayIndex;
                ItineraryItemResolver.Match anchor = null;
                if (command.targetName != null && !command.targetName.isBlank()) {
                    List<ItineraryItemResolver.Match> anchors =
                        resolveMatches(current, command);
                    if (anchors.isEmpty()) {
                        result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                                locateMessage(current, command, anchors)));
                        continue;
                    }
                    if (anchors.size() > 1) {
                        storePendingForAdd(userId, itineraryId, segments.subList(i + 1, segments.size()),
                                dayContext, command.targetName, anchors, poi.getId(), poi.getName());
                        fillChoices(result, anchors);
                        summarize(result);
                        result.setAction("ADD");
                        result.setRequiresChoice(true);
                        result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复加在哪个后面（1~%d）。",
                                command.targetName, anchors.size(), anchors.size()));
                        return;
                    }
                    anchor = anchors.get(0);
                    if (day == null) day = anchor.dayIndex();
                }
                if (day == null) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明加到第几天，例如「第二天加个西湖」");
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                        addPoint(userId, itineraryId, day, poi.getId(), poi.getName(),
                                anchor == null ? null : anchor.itemId(),
                                anchor == null ? null : anchor.poiName(), result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.ADD_DAY_ACTION) {
                int count = command.count() == null ? 1 : command.count();
                if (count != 1) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "一次只能加一天，请分多次发送，例如「加一天」");
                }
                result.setApplied(true);
                result.setDetail(itineraryService.addDay(userId, itineraryId, true, null, null));
                current = result.getDetail();
                result.getResults().add(new ItineraryAdjustResult.Outcome("ADD_DAY_ACTION", String.format(
                        "已添加第 %d 天（默认沿用相邻酒店），可撤销。", current.getDayCount())));
                continue;
            }

            if (command.action == Action.REMOVE_DAY_ACTION) {
                int days = current.getDayCount() == null ? 0 : current.getDayCount();
                int day = command.dayIndex() == null ? days : command.dayIndex();
                if (day == -1) day = days;
                if (day < 1 || day > days) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "天数超出行程范围");
                }
                ItineraryDayVO targetDay = dayOf(current, day);
                int itemCount = targetDay == null || targetDay.getItems() == null
                        ? 0 : targetDay.getItems().size();
                if (!confirmed) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_DAY_ACTION",
                            String.format("将删除第 %d 天（含 %d 个点位）。", day, itemCount)));
                    summarize(result);
                    result.setAction("REMOVE_DAY_ACTION");
                    result.setRequiresConfirmation(true);
                    result.setMessage(String.format("将删除第 %d 天（含 %d 个点位），确认后执行，10 分钟内可撤销。",
                            day, itemCount));
                    return;
                }
                boolean force = targetDay != null && targetDay.getItems() != null
                        && targetDay.getItems().stream()
                        .anyMatch(item -> !"lodging".equals(item.getItemType()));
                result.setApplied(true);
                result.setDetail(itineraryService.removeDay(userId, itineraryId, day, force));
                current = result.getDetail();
                result.getResults().add(new ItineraryAdjustResult.Outcome("REMOVE_DAY_ACTION", String.format(
                        "已删除第 %d 天（%d 个点位），可撤销。", day, itemCount)));
                continue;
            }

            if (command.action == Action.MOVE_ITEM) {
                int days = current.getDayCount() == null ? 0 : current.getDayCount();
                int targetDay = command.count() == null ? 0 : command.count();
                if (targetDay < 1 || targetDay > days) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "目标天数超出行程范围");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    storePendingForNumber(userId, itineraryId, segments.subList(i + 1, segments.size()),
                            dayContext, command.targetName, matches, "MOVE", targetDay);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("MOVE_ITEM");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要移动的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match source = matches.get(0);
                if ("lodging".equals(source.itemType())) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM",
                            "住宿不能跨天移动，可以用「换酒店」或「加一天」来调整。"));
                    continue;
                }
                if (source.dayIndex().equals(targetDay)) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM",
                            String.format("「%s」已经在第 %d 天，无需移动。", source.poiName(), targetDay)));
                    continue;
                }
                result.setApplied(true);
                result.setDetail(itineraryService.moveItem(userId, itineraryId, source.itemId(), targetDay));
                current = result.getDetail();
                result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM", String.format(
                        "已把「%s」从第 %d 天移到第 %d 天，可撤销。",
                        source.poiName(), source.dayIndex(), targetDay)));
                continue;
            }

            if (command.action == Action.RELAX_DAY || command.action == Action.REMOVE_POINTS) {
                // 多动作已在整句确认后进入这里，直接按 confirmed=true 执行
                String message = command.action == Action.RELAX_DAY
                        ? relaxDay(userId, itineraryId, command.dayIndex, true, result)
                        : removePoints(userId, itineraryId, command.dayIndex,
                        command.count() == null ? 1 : command.count(), true, result);
                current = result.getDetail();
                result.getResults().add(new ItineraryAdjustResult.Outcome(command.action.name(), message));
                continue;
            }

            if (command.action == Action.STAY) {
                int minutes = command.count() == null ? 0 : command.count();
                if (minutes < 15 || minutes > 480) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "停留时间请设置在 15~480 分钟");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("STAY",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    storePendingForNumber(userId, itineraryId, segments.subList(i + 1, segments.size()),
                            dayContext, command.targetName, matches, "STAY", minutes);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("STAY");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要调整的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match stayTarget = matches.get(0);
                if ("lodging".equals(stayTarget.itemType())) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("STAY",
                            String.format("「%s」是住宿，不支持修改停留时长；可以说「酒店18点入住」。",
                                    stayTarget.poiName())));
                    continue;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("STAY",
                        updateStay(userId, itineraryId, stayTarget, minutes, result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.TRAVEL) {
                if (command.targetName == null || command.targetName.isBlank()) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明哪一段，例如「把到西湖这段改成骑行」");
                }
                List<ItineraryItemResolver.Match> matches =
                        resolveMatches(current, command);
                if (matches.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL",
                            locateMessage(current, command, matches)));
                    continue;
                }
                if (matches.size() > 1) {
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            command.targetName, matches, "TRAVEL", command.replacementName);
                    fillChoices(result, matches);
                    summarize(result);
                    result.setAction("TRAVEL");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复要调整的序号（1~%d）。",
                            command.targetName, matches.size(), matches.size()));
                    return;
                }
                ItineraryItemResolver.Match target = matches.get(0);
                if (isFirstOfDay(current, target)) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL",
                            String.format("「%s」是当天第一个点，没有到它的交通段。", target.poiName())));
                    continue;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL",
                        updateTravelMode(userId, itineraryId, target, command.replacementName, result)));
                current = result.getDetail();
                continue;
            }

            if (command.action == Action.TRAVEL_DAY) {
                if (command.dayIndex == null) {
                    throw new BizException(ErrorCode.INVALID_PARAM, "请说明第几天，例如「第二天打车」");
                }
                result.setApplied(true);
                result.setDetail(itineraryService.updateDayTravelMode(
                        userId, itineraryId, command.dayIndex, command.replacementName));
                current = result.getDetail();
                result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL_DAY", String.format(
                        "已把第 %d 天全部路段改为%s，并顺延当天时刻、重算费用，可撤销。",
                        command.dayIndex, modeLabel(command.replacementName))));
                continue;
            }

            if (command.action == Action.LODGING_TIME) {
                List<ItineraryItemResolver.Match> lodgings = lodgings(current, command.dayIndex);
                if (lodgings.isEmpty()) {
                    result.getResults().add(new ItineraryAdjustResult.Outcome("LODGING_TIME",
                            command.dayIndex == null ? "这份行程还没有住宿条目。"
                                    : String.format("第 %d 天没有住宿条目。", command.dayIndex)));
                    continue;
                }
                if (lodgings.size() > 1) {
                    storePending(userId, itineraryId, segments.subList(i + 1, segments.size()), dayContext,
                            null, lodgings, "LODGING_TIME", command.replacementName);
                    fillChoices(result, lodgings);
                    summarize(result);
                    result.setAction("LODGING_TIME");
                    result.setRequiresChoice(true);
                    result.setMessage(String.format("有 %d 个住宿条目，请回复要调整的序号（1~%d）。",
                            lodgings.size(), lodgings.size()));
                    return;
                }
                result.getResults().add(new ItineraryAdjustResult.Outcome("LODGING_TIME",
                        updateLodgingTime(userId, itineraryId, lodgings.get(0), command.replacementName, result)));
                current = result.getDetail();
                continue;
            }

            String message = switch (command.action) {
                case LOCK -> lock(userId, itineraryId, command.itemId, command.locked, result);
                case REPLACE -> replace(userId, itineraryId, command.itemId, command.poiId, result);
                default -> throw unsupported(segments.get(i));
            };
            result.getResults().add(new ItineraryAdjustResult.Outcome(command.action.name(), message));
            if (result.getDetail() != null) current = result.getDetail();
        }
        summarize(result);
    }

    private List<ItineraryItemResolver.Match> locateMatches(ItineraryDetailVO detail, Command command) {
        if (command.targetName == null || command.targetName.isBlank()) {
            return itemResolver.list(detail, command.dayIndex);
        }
        return resolveMatches(detail, command);
    }

    /** 目标既可以是名称，也可以是「第二个 / 最后一个 / 第三个餐厅」这样的顺序位置 */
    private List<ItineraryItemResolver.Match> resolveMatches(ItineraryDetailVO detail, Command command) {
        PositionSpec spec = positionSpecOf(command.targetName);
        if (spec != null) {
            return itemResolver.findByPosition(detail, command.dayIndex, spec.position(), spec.itemType());
        }
        return itemResolver.find(detail, command.dayIndex, command.targetName);
    }

    /** 识别「第二个」「第2个」「最后一个」「第三个餐厅」等位置说法；-1 表示最后一个 */
    static Integer positionOf(String name) {
        PositionSpec spec = positionSpecOf(name);
        return spec == null ? null : spec.position();
    }

    /** 位置 + 类型；itemType 为 null 表示不限景点/餐饮 */
    static PositionSpec positionSpecOf(String name) {
        if (name == null) return null;
        Matcher matcher = POSITION_NAME.matcher(name.trim());
        if (!matcher.matches()) return null;
        int position;
        if (matcher.group(1) == null) {
            position = -1;
        } else {
            Integer value = chineseDay(matcher.group(1));
            if (value == null || value < 1) return null;
            position = value;
        }
        return new PositionSpec(position, positionItemType(matcher.group(2)));
    }

    private static String positionItemType(String label) {
        if (label == null || label.isBlank()) return null;
        return switch (label) {
            case "景点", "景区" -> "visit";
            case "餐厅", "餐饮", "饭店", "吃饭", "美食" -> "meal";
            case "住宿", "酒店" -> "lodging";
            default -> null;
        };
    }

    /** 位置表达式保留类型词，普通名称仍走清洗逻辑 */
    static String targetNameOf(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (positionSpecOf(text) != null) return text;
        return locateName(text);
    }

    private String locateMessage(ItineraryDetailVO detail, Command command,
                                 List<ItineraryItemResolver.Match> matches) {
        if (command.targetName == null || command.targetName.isBlank()) {
            if (command.dayIndex == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "请说明第几天，例如「第2天有哪些点」");
            }
            if (matches.isEmpty()) {
                return String.format("第 %d 天还没有安排任何点位。", command.dayIndex);
            }
            String names = String.join("、", matches.stream()
                    .map(match -> (match.arriveTime() == null ? "" : match.arriveTime() + " ") + match.poiName())
                    .toList());
            return String.format("第 %d 天共 %d 个点：%s。", command.dayIndex, matches.size(), names);
        }
        if (matches.isEmpty()) {
            PositionSpec spec = positionSpecOf(command.targetName);
            if (spec != null) {
                String scope = command.dayIndex == null ? "整份行程" : "第 " + command.dayIndex + " 天";
                List<ItineraryItemResolver.Match> all = itemResolver.list(detail, command.dayIndex);
                if ("lodging".equals(spec.itemType())) {
                    boolean hasLodging = all.stream().anyMatch(match -> "lodging".equals(match.itemType()));
                    return hasLodging
                            ? String.format("%s只有住宿，没有可操作的景点或餐厅；住宿可以改入住时间或换酒店。", scope)
                            : String.format("%s没有住宿。", scope);
                }
                long count = all.stream()
                        .filter(match -> !"lodging".equals(match.itemType()))
                        .filter(match -> spec.itemType() == null || spec.itemType().equals(match.itemType()))
                        .count();
                String typeLabel = batchTypeLabel(spec.itemType());
                String ordinal = spec.position() < 0 ? "最后一个" : "第 " + spec.position() + " 个";
                if (count == 0) {
                    boolean hasLodging = all.stream().anyMatch(match -> "lodging".equals(match.itemType()));
                    return hasLodging
                            ? String.format("%s只有住宿，没有可操作的景点或餐厅；住宿可以改入住时间或换酒店。", scope)
                            : String.format("%s还没有可调整的%s。", scope, typeLabel);
                }
                return String.format("%s只有 %d 个可操作的%s，没有%s%s；可以改用名称指定具体点位。",
                        scope, count, typeLabel, ordinal, typeLabel);
            }
            String scope = command.dayIndex == null ? "行程里" : "第 " + command.dayIndex + " 天";
            List<ItineraryItemResolver.Match> available = itemResolver.list(detail, command.dayIndex);
            String hint = available.isEmpty() ? ""
                    : "可用的有：" + String.join("、", available.stream()
                    .map(ItineraryItemResolver.Match::poiName).distinct().limit(8).toList()) + "。";
            return String.format("在%s没有找到「%s」。%s", scope, command.targetName, hint);
        }
        ItineraryItemResolver.Match match = matches.get(0);
        return String.format("找到了：%s（%s）。", match.poiName(), match.position());
    }

    private ItineraryAdjustResult choosePending(Long userId, Long itineraryId, int index,
                                                ItineraryDetailVO detail) {
        String key = pendingKey(userId, itineraryId);
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "没有待选择的条目，请重新发送指令");
        }
        redisTemplate.delete(key);
        AssistantPendingChoice pending;
        try {
            pending = objectMapper.readValue(json, AssistantPendingChoice.class);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.SERVER_ERROR, "选择状态已失效，请重新发送指令");
        }
        // 暂停前已执行的步骤先并入当前批次，整句话最终仍是一步撤销
        itineraryService.mergeUndoBatch(userId, itineraryId, pending.getBatchId());
        String action = pending.getAction() == null ? "LOCATE" : pending.getAction();
        boolean poiChoice = "REPLACE_POI".equals(action) || "ADD_POI".equals(action);
        List<Long> candidates = poiChoice ? pending.getCandidatePoiIds() : pending.getCandidateItemIds();
        // 只按当前页的候选校验序号，页码偏移由后端换算
        List<Long> pageCandidates = pageSlice(candidates, pending.getPage());
        if (index < 1 || index > pageCandidates.size()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    String.format("请回复 1~%d 之间的序号", pageCandidates.size()));
        }
        Long selectedId = pageCandidates.get(index - 1);
        ItineraryItemResolver.Match chosen = poiChoice ? null
                : itemResolver.findById(detail, selectedId);
        ItineraryAdjustResult result = new ItineraryAdjustResult();
        if ("REPLACE_POI".equals(action)) {
            Long itemId = pending.getCandidateItemIds().isEmpty()
                    ? null : pending.getCandidateItemIds().get(0);
            ItineraryItemResolver.Match source = itemId == null ? null : itemResolver.findById(detail, itemId);
            if (source == null) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                        "源条目已变化，请重新发送指令。"));
            } else {
                result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                        replaceByPoiId(userId, itineraryId, source, selectedId,
                                pendingPoiName(detail, pending, selectedId), result)));
            }
        } else if ("ADD_POI".equals(action)) {
            Long poiId = selectedId;
            Integer day = pending.getDayIndex();
            String anchorName = pending.getTargetName();
            List<ItineraryItemResolver.Match> anchors =
                    anchorName == null || anchorName.isBlank()
                            ? List.of() : itemResolver.find(detail, day, anchorName);
            if (!anchors.isEmpty() && anchors.size() > 1) {
                storePendingForAdd(userId, itineraryId, pending.getRemaining(), day, anchorName,
                        anchors, poiId, pending.getReplacementName());
                fillChoices(result, anchors);
                summarize(result);
                result.setAction("ADD");
                result.setRequiresChoice(true);
                result.setMessage(String.format("「%s」匹配到 %d 个条目，请回复加在哪个后面（1~%d）。",
                        anchorName, anchors.size(), anchors.size()));
                return result;
            }
            if (anchors.isEmpty() && anchorName != null && !anchorName.isBlank()) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                        String.format("在行程里没有找到「%s」，请换一个参考点位。", anchorName)));
            } else if (!anchors.isEmpty() && day == null) {
                day = anchors.get(0).dayIndex();
            }
            if (day == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "请说明加到第几天，例如「第二天加个西湖」");
            }
            ItineraryItemResolver.Match anchor = anchors.isEmpty() ? null : anchors.get(0);
            result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                    addPoint(userId, itineraryId, day, poiId,
                            pendingPoiName(detail, pending, poiId),
                            anchor == null ? null : anchor.itemId(),
                            anchor == null ? null : anchor.poiName(), result)));
        } else if (chosen == null) {
            result.getResults().add(new ItineraryAdjustResult.Outcome(action,
                    "已选中该条目，但它已被修改，请重新发送指令。"));
        } else if ("DELETE".equals(action)) {
            result.getResults().add(new ItineraryAdjustResult.Outcome("DELETE",
                    delete(userId, itineraryId, chosen, result)));
        } else if ("REPLACE".equals(action)) {
            boolean sourceLodging = "lodging".equals(chosen.itemType());
            List<Poi> targets = poiNameResolver.resolveCandidates(pending.getReplacementName(), sourceLodging).stream()
                    .filter(poi -> sourceLodging == "住宿服务".equals(poi.getCategoryL1()))
                    .toList();
            if (targets.isEmpty()) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                        String.format("没找到「%s」，请换一个更完整的景点或餐厅名称。",
                                pending.getReplacementName())));
            } else if (targets.size() > 1) {
                storePendingForPoi(userId, itineraryId, pending.getRemaining(), pending.getDayIndex(),
                        "REPLACE_POI", chosen.itemId(), targets, null, pending.getReplacementName());
                fillPoiChoices(result, targets);
                summarize(result);
                result.setAction("REPLACE_NAME");
                result.setRequiresChoice(true);
                result.setMessage(String.format("「%s」匹配到 %d 个地点，请回复要换成哪一个（1~%d）。",
                        pending.getReplacementName(), targets.size(), targets.size()));
                return result;
            } else {
                result.getResults().add(new ItineraryAdjustResult.Outcome("REPLACE_NAME",
                        replaceByPoi(userId, itineraryId, chosen, targets.get(0),
                                pending.getReplacementName(), result)));
            }
        } else if ("LOCK".equals(action) || "UNLOCK".equals(action)) {
            result.getResults().add(new ItineraryAdjustResult.Outcome("LOCK_NAME",
                    lockByName(userId, itineraryId, chosen, "LOCK".equals(action), result)));
        } else if ("ADD".equals(action)) {
            if (pending.getTargetPoiId() == null) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                        "要添加的点位已失效，请重新发送指令。"));
            } else {
                int day = pending.getDayIndex() != null ? pending.getDayIndex() : chosen.dayIndex();
                result.getResults().add(new ItineraryAdjustResult.Outcome("ADD",
                        addPoint(userId, itineraryId, day, pending.getTargetPoiId(),
                                pending.getReplacementName(), chosen.itemId(), chosen.poiName(), result)));
            }
        } else if ("STAY".equals(action)) {
            result.getResults().add(new ItineraryAdjustResult.Outcome("STAY",
                    updateStay(userId, itineraryId, chosen,
                            pending.getNumber() == null ? 0 : pending.getNumber(), result)));
        } else if ("TRAVEL".equals(action)) {
            if (isFirstOfDay(detail, chosen)) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL",
                        String.format("「%s」是当天第一个点，没有到它的交通段。", chosen.poiName())));
            } else {
                result.getResults().add(new ItineraryAdjustResult.Outcome("TRAVEL",
                        updateTravelMode(userId, itineraryId, chosen, pending.getReplacementName(), result)));
            }
        } else if ("LODGING_TIME".equals(action)) {
            result.getResults().add(new ItineraryAdjustResult.Outcome("LODGING_TIME",
                    updateLodgingTime(userId, itineraryId, chosen, pending.getReplacementName(), result)));
        } else if ("MOVE".equals(action)) {
            if ("lodging".equals(chosen.itemType())) {
                result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM",
                        "住宿不能跨天移动，可以用「换酒店」或「加一天」来调整。"));
            } else {
                result.setApplied(true);
                result.setDetail(itineraryService.moveItem(userId, itineraryId, chosen.itemId(),
                        pending.getNumber()));
                result.getResults().add(new ItineraryAdjustResult.Outcome("MOVE_ITEM", String.format(
                        "已把「%s」从第 %d 天移到第 %d 天，可撤销。",
                        chosen.poiName(), chosen.dayIndex(), pending.getNumber())));
            }
        } else {
            result.getResults().add(new ItineraryAdjustResult.Outcome("LOCATE",
                    String.format("已选中：%s（%s）。", chosen.poiName(), chosen.position())));
        }
        if (!pending.getRemaining().isEmpty()) {
            ItineraryDetailVO current = result.getDetail() != null ? result.getDetail() : detail;
            runSegments(userId, itineraryId, pending.getRemaining(), pending.getDayIndex(), result, current, true);
            return result;
        }
        summarize(result);
        return result;
    }

    /**
     * 「换一批」：候选超过 8 个时轮换到下一页，到末尾回到第一页。
     * 序号始终按当前页从 1 开始，页码偏移在 choosePending 里换算。
     */
    private ItineraryAdjustResult nextChoices(Long userId, Long itineraryId, ItineraryDetailVO detail) {
        String key = pendingKey(userId, itineraryId);
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "没有待选择的条目，请重新发送指令");
        }
        AssistantPendingChoice pending;
        try {
            pending = objectMapper.readValue(json, AssistantPendingChoice.class);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.SERVER_ERROR, "选择状态已失效，请重新发送指令");
        }
        String action = pending.getAction() == null ? "LOCATE" : pending.getAction();
        boolean poiChoice = "REPLACE_POI".equals(action) || "ADD_POI".equals(action);
        ItineraryAdjustResult result = new ItineraryAdjustResult();
        result.setAction(action);
        result.setRequiresChoice(true);
        if (poiChoice) {
            List<AssistantPendingChoice.PoiOption> saved = pending.getCandidatePois();
            if (!saved.isEmpty()) {
                int pages = pageCount(saved.size());
                int page = (Math.max(pending.getPage(), 0) + 1) % pages;
                pending.setPage(page);
                savePending(userId, itineraryId, pending);
                fillPoiOptions(result, pageSlice(saved, page), 0);
                result.setChoiceTotal(saved.size());
                result.setHasMoreChoices(pages > 1);
                result.setMessage(String.format(
                        "「%s」共 %d 个地点，当前第 %d/%d 页；回复序号继续，或再「换一批」。",
                        pending.getReplacementName(), saved.size(), page + 1, pages));
                return result;
            }
            List<Poi> all = pendingPoiCandidates(detail, pending);
            int pages = pageCount(all.size());
            int page = (Math.max(pending.getPage(), 0) + 1) % pages;
            pending.setPage(page);
            savePending(userId, itineraryId, pending);
            fillPoiChoices(result, pageSlice(all, page), 0);
            result.setChoiceTotal(all.size());
            result.setHasMoreChoices(pages > 1);
            result.setMessage(String.format(
                    "「%s」共 %d 个地点，当前第 %d/%d 页；回复序号继续，或再「换一批」。",
                    pending.getReplacementName(), all.size(), page + 1, pages));
            return result;
        }
        List<Long> ids = pending.getCandidateItemIds();
        int pages = pageCount(ids.size());
        int page = (Math.max(pending.getPage(), 0) + 1) % pages;
        pending.setPage(page);
        savePending(userId, itineraryId, pending);
        List<ItineraryItemResolver.Match> pageMatches = new ArrayList<>();
        for (Long id : pageSlice(ids, page)) {
            ItineraryItemResolver.Match match = itemResolver.findById(detail, id);
            if (match != null) {
                pageMatches.add(match);
            }
        }
        fillChoices(result, pageMatches, 0);
        result.setChoiceTotal(ids.size());
        result.setHasMoreChoices(pages > 1);
        result.setMessage(String.format("「%s」共 %d 个条目，当前第 %d/%d 页；回复序号继续，或再「换一批」。",
                pending.getTargetName() == null ? "候选" : pending.getTargetName(),
                ids.size(), page + 1, pages));
        return result;
    }

    private static int pageCount(int total) {
        return Math.max(1, (total + CHOICE_PAGE_SIZE - 1) / CHOICE_PAGE_SIZE);
    }

    /** 还原待选的目标地点列表，保持暂存时的候选顺序 */
    private List<Poi> pendingPoiCandidates(ItineraryDetailVO detail, AssistantPendingChoice pending) {
        boolean lodging = false;
        if ("REPLACE_POI".equals(pending.getAction()) && !pending.getCandidateItemIds().isEmpty()) {
            ItineraryItemResolver.Match source =
                    itemResolver.findById(detail, pending.getCandidateItemIds().get(0));
            lodging = source != null && "lodging".equals(source.itemType());
        }
        boolean targetLodging = lodging;
        List<Poi> resolved = poiNameResolver.resolveCandidates(pending.getReplacementName(), targetLodging).stream()
                .filter(poi -> targetLodging == "住宿服务".equals(poi.getCategoryL1()))
                .toList();
        Map<Long, Poi> byId = new LinkedHashMap<>();
        for (Poi poi : resolved) {
            byId.put(poi.getId(), poi);
        }
        List<Poi> ordered = new ArrayList<>();
        for (Long id : pending.getCandidatePoiIds()) {
            Poi poi = byId.get(id);
            if (poi != null) {
                ordered.add(poi);
            }
        }
        return ordered;
    }

    /** 用户选中的目标地点标准名；解析不到时退回原始说法 */
    private String pendingPoiName(ItineraryDetailVO detail, AssistantPendingChoice pending, Long poiId) {
        for (AssistantPendingChoice.PoiOption option : pending.getCandidatePois()) {
            if (Objects.equals(option.getId(), poiId) && option.getName() != null) {
                return option.getName();
            }
        }
        for (Poi poi : pendingPoiCandidates(detail, pending)) {
            if (Objects.equals(poi.getId(), poiId)) {
                return poi.getName();
            }
        }
        return pending.getReplacementName();
    }

    private void summarize(ItineraryAdjustResult result) {
        if (result.getResults().isEmpty()) return;
        result.setAction(result.getResults().size() == 1
                ? result.getResults().get(0).getAction() : "MULTI");
        result.setMessage(String.join("；", result.getResults().stream()
                .map(ItineraryAdjustResult.Outcome::getMessage).toList()));
        // 只有真正改动了行程（返回了最新详情）才算已应用；单纯查询或未找到不算
        result.setApplied(result.getDetail() != null);
    }

    static Command parse(String rawText) {
        String text = normalizeText(rawText);
        Matcher replace = REPLACE.matcher(text);
        if (replace.find()) {
            return new Command(Action.REPLACE, null, positive(replace.group(1)), positive(replace.group(2)),
                    null, null, null, null);
        }
        Command structure = parseStructure(text);
        if (structure != null) {
            return structure;
        }
        Matcher lock = LOCK.matcher(text);
        if (lock.find()) {
            boolean unlock = lock.group(1).matches("取消.*|解锁|不必去");
            return new Command(Action.LOCK, null, positive(lock.group(2)), null, !unlock, null, null, null);
        }
        Command lockByName = parseLockByName(text);
        if (lockByName != null) {
            return lockByName;
        }
        Command batchRemove = parseBatchRemove(text);
        if (batchRemove != null) {
            return batchRemove;
        }
        Command delete = parseDelete(text);
        if (delete != null) {
            return delete;
        }
        Matcher remove = REMOVE_DAY_POINTS.matcher(text);
        if (remove.find()) {
            return new Command(Action.REMOVE_POINTS, chineseDay(remove.group(1)), null, null, null,
                    countOf(remove.group(2)), null, null);
        }
        Matcher removeFirst = REMOVE_POINTS_DAY.matcher(text);
        if (removeFirst.find()) {
            return new Command(Action.REMOVE_POINTS, chineseDay(removeFirst.group(1)), null, null, null,
                    countOf(removeFirst.group(2)), null, null);
        }
        Matcher relax = RELAX_DAY.matcher(text);
        if (relax.find()) {
            return new Command(Action.RELAX_DAY, chineseDay(relax.group(1)), null, null, null, null, null, null);
        }
        if (CHEAP_LODGING.matcher(text).find()) {
            return new Command(Action.REPLAN, null, null, null, null, null, null, null);
        }
        Command replaceByName = parseReplaceByName(text);
        if (replaceByName != null) {
            return replaceByName;
        }
        Command add = parseAdd(text);
        if (add != null) {
            return add;
        }
        Command adjust = parseAdjustments(text);
        if (adjust != null) {
            return adjust;
        }
        Integer day = dayOf(text);
        String name = targetNameOf(text);
        if (isLocate(text, name)) {
            return new Command(Action.LOCATE, day, null, null, null, null, name, null);
        }
        return null;
    }

    /** 解析加天、删天、跨天移动；结构类动作放在删除/删点之前，避免「删掉第三天」被当成删点位 */
    private static Command parseStructure(String text) {
        Matcher addDay = ADD_DAY_ACTION.matcher(text);
        if (addDay.matches()) {
            Integer count = addDay.group(1) == null ? 1 : chineseDay(addDay.group(1));
            return new Command(Action.ADD_DAY_ACTION, null, null, null, null,
                    count == null ? 1 : count, null, null);
        }
        Matcher removeFirst = REMOVE_DAY_VERB_FIRST.matcher(text);
        if (removeFirst.matches()) {
            return removeDayCommand(removeFirst.group(1));
        }
        Matcher removeSuffix = REMOVE_DAY_SUFFIX.matcher(text);
        if (removeSuffix.matches()) {
            return removeDayCommand(removeSuffix.group(1));
        }
        Matcher move = MOVE_ITEM.matcher(text);
        if (move.matches()) {
            String name = targetNameOf(move.group(2));
            if (!name.isBlank()) {
                return new Command(Action.MOVE_ITEM,
                        move.group(1) == null ? null : chineseDay(move.group(1)),
                        null, null, null, chineseDay(move.group(3)), name, null);
            }
        }
        return null;
    }

    /** dayText 为空表示「最后一天」，用 -1 占位，执行时再换算 */
    private static Command removeDayCommand(String dayText) {
        Integer day = dayText == null ? -1 : chineseDay(dayText);
        return new Command(Action.REMOVE_DAY_ACTION, day, null, null, null, null, null, null);
    }

    /** 解析「把 A 换成 B」；数量/ID 写法已在更前面处理 */
    private static Command parseReplaceByName(String text) {
        Matcher matcher = REPLACE_BY_NAME.matcher(text);
        if (!matcher.matches()) return null;
        String source = targetNameOf(matcher.group(2));
        String target = locateName(matcher.group(3));
        if (source.isBlank() || target.isBlank()
                || COUNT_ONLY_NAME.matcher(source).find() || COUNT_ONLY_NAME.matcher(target).find()) {
            return null;
        }
        return new Command(Action.REPLACE_NAME,
                matcher.group(1) == null ? null : chineseDay(matcher.group(1)),
                null, null, null, null, source, target);
    }

    /** 解析加点：可指定「第X天」，也可用「X后面」指定插入位置 */
    private static Command parseAdd(String text) {
        Matcher after = ADD_AFTER.matcher(text);
        if (after.matches()) {
            String target = addTarget(after.group(3));
            String anchor = targetNameOf(after.group(2)).replaceFirst("^(?:在|从)", "");
            if (target != null && !anchor.isBlank()) {
                return new Command(Action.ADD, dayOfGroup(after.group(1)), null, null, null, null,
                        anchor, target);
            }
        }
        Matcher direct = ADD_DAY.matcher(text);
        if (direct.matches()) {
            String target = addTarget(direct.group(2));
            if (target != null) {
                return new Command(Action.ADD, dayOfGroup(direct.group(1)), null, null, null, null,
                        null, target);
            }
        }
        return null;
    }

    private static Integer dayOfGroup(String value) {
        return value == null ? null : chineseDay(value);
    }

    /** 解析停留时长、交通方式、入住时间三类调整 */
    private static Command parseAdjustments(String text) {
        Matcher stay = STAY_TIME.matcher(text);
        if (stay.matches()) {
            Integer minutes = stayMinutes(stay.group(3), stay.group(4));
            String name = targetNameOf(stay.group(2));
            if (minutes != null && !name.isBlank()) {
                return new Command(Action.STAY, dayOfGroup(stay.group(1)),
                        null, null, null, minutes, name, null);
            }
        }
        Matcher lodging = LODGING_TIME.matcher(text);
        if (lodging.matches()) {
            String clock = normalizeClock(lodging.group(2), lodging.group(3));
            if (clock != null) {
                return new Command(Action.LODGING_TIME, dayOfGroup(lodging.group(1)),
                        null, null, null, null, null, clock);
            }
        }
        Matcher travelItem = TRAVEL_ITEM.matcher(text);
        if (travelItem.matches()) {
            String mode = travelMode(travelItem.group(3));
            if (mode != null) {
                String anchor = targetNameOf(travelItem.group(2));
                if (anchor.equals("这") || anchor.equals("那") || anchor.equals("该")) {
                    anchor = "";
                }
                return new Command(Action.TRAVEL, dayOfGroup(travelItem.group(1)),
                        null, null, null, null, anchor, mode);
            }
        }
        Matcher travelDay = TRAVEL_DAY.matcher(text);
        if (travelDay.matches()) {
            String mode = travelMode(travelDay.group(2));
            if (mode != null) {
                return new Command(Action.TRAVEL_DAY, dayOfGroup(travelDay.group(1)),
                        null, null, null, null, null, mode);
            }
        }
        return null;
    }

    private static Integer stayMinutes(String number, String unit) {
        double value;
        try {
            value = Double.parseDouble(number);
        } catch (NumberFormatException e) {
            BigDecimal parsed = RuleIntentParser.parseChineseNumber(number);
            if (parsed == null) return null;
            value = parsed.doubleValue();
        }
        boolean hours = unit.contains("小时") || "钟头".equals(unit);
        return (int) Math.round(hours ? value * 60 : value);
    }

    private static String normalizeClock(String hourText, String minuteText) {
        int hour = Integer.parseInt(hourText);
        int minute = minuteText == null || minuteText.isBlank() ? 0 : Integer.parseInt(minuteText);
        if (hour > 23 || minute > 59) return null;
        return String.format("%02d:%02d", hour, minute);
    }

    private static String travelMode(String label) {
        return switch (label) {
            case "步行" -> "walk";
            case "骑行", "骑车" -> "cycling";
            case "打车", "出租车", "滴滴" -> "driving";
            case "自驾", "开车" -> "self_drive";
            case "公交", "地铁", "公共交通" -> "transit";
            default -> null;
        };
    }

    private static String modeLabel(String mode) {
        return switch (mode == null ? "" : mode) {
            case "walk" -> "步行";
            case "cycling" -> "骑行";
            case "driving" -> "打车";
            case "self_drive" -> "自驾";
            default -> "公交地铁";
        };
    }

    private static String addTarget(String raw) {
        String name = locateName(raw == null ? "" : raw);
        if (name.isBlank() || name.equals("一下") || name.equals("一天") || name.equals("吧")
                || name.equals("呢") || COUNT_ONLY_NAME.matcher(name).find()) {
            return null;
        }
        return name;
    }

    /** 解析名称形式的必去/取消必去；数量或 ID 写法已在更前面处理 */
    private static Command parseLockByName(String text) {
        Matcher prefixUnlock = UNLOCK_NAME_PREFIX.matcher(text);
        if (prefixUnlock.matches()) {
            Command command = lockOf(prefixUnlock.group(1), prefixUnlock.group(2), false);
            if (command != null) return command;
        }
        Matcher suffixUnlock = UNLOCK_NAME_SUFFIX.matcher(text);
        if (suffixUnlock.matches()) {
            Command command = lockOf(suffixUnlock.group(1), suffixUnlock.group(2), false);
            if (command != null) return command;
        }
        Matcher prefixLock = LOCK_NAME_PREFIX.matcher(text);
        if (prefixLock.matches()) {
            Command command = lockOf(prefixLock.group(1), prefixLock.group(2), true);
            if (command != null) return command;
        }
        Matcher suffixLock = LOCK_NAME_SUFFIX.matcher(text);
        if (suffixLock.matches()) {
            return lockOf(suffixLock.group(1), suffixLock.group(2), true);
        }
        return null;
    }

    private static Command lockOf(String dayText, String rawName, boolean locked) {
        String name = targetNameOf(rawName);
        String raw = rawName == null ? "" : rawName.trim();
        if (name.isBlank() || name.equals("锁定") || name.equals("必去") || name.equals("取消必去")
                || COUNT_ONLY_NAME.matcher(raw).find() || COUNT_ONLY_NAME.matcher(name).find()) {
            return null;
        }
        return new Command(Action.LOCK_NAME, dayText == null ? null : chineseDay(dayText),
                null, null, locked, null, name, null);
    }

    /** 解析「删掉所有餐饮」「把所有景点删掉」；targetName 存 itemType（meal/visit） */
    private static Command parseBatchRemove(String text) {
        Matcher matcher = BATCH_REMOVE_VERB_FIRST.matcher(text);
        if (!matcher.matches()) {
            matcher = BATCH_REMOVE_SUFFIX.matcher(text);
            if (!matcher.matches()) return null;
        }
        String type = batchTypeCode(matcher.group(2));
        if (type == null) return null;
        return new Command(Action.REMOVE_TYPE, dayOfGroup(matcher.group(1)),
                null, null, null, null, type, null);
    }

    private static String batchTypeCode(String label) {
        if (label == null) return null;
        return switch (label) {
            case "餐饮", "餐厅", "美食", "吃饭" -> "meal";
            case "景点", "景区" -> "visit";
            default -> null;
        };
    }

    /** 批量类型的中文描述 */
    private static String batchTypeLabel(String type) {
        if ("meal".equals(type)) return "餐饮";
        if ("visit".equals(type)) return "景点";
        return "点位";
    }

    /** 解析「删掉某天某个名称的条目」；数量表达式（如「两个点」）返回 null，交给按数量删除 */
    private static Command parseDelete(String text) {
        Matcher verbFirst = DELETE_BY_VERB_FIRST.matcher(text);
        if (verbFirst.find()) {
            Command command = deleteOf(verbFirst.group(1), verbFirst.group(2));
            if (command != null) return command;
        }
        Matcher verbLast = DELETE_BY_VERB_LAST.matcher(text);
        if (verbLast.find()) {
            Command command = deleteOf(verbLast.group(1), verbLast.group(2));
            if (command != null) return command;
        }
        Matcher subjectFirst = DELETE_SUBJECT_FIRST.matcher(text);
        if (subjectFirst.matches()) {
            return deleteOf(subjectFirst.group(1), subjectFirst.group(2));
        }
        return null;
    }

    private static Command deleteOf(String dayText, String rawName) {
        String name = targetNameOf(rawName);
        String raw = rawName == null ? "" : rawName.trim();
        if (name.isBlank() || COUNT_ONLY_NAME.matcher(raw).find() || COUNT_ONLY_NAME.matcher(name).find()) {
            return null;
        }
        return new Command(Action.DELETE, dayText == null ? null : chineseDay(dayText),
                null, null, null, null, name, null);
    }

    private static boolean isLocate(String text, String name) {        if (name.isBlank()) {
            return LOCATE_HINT.matcher(text).find();
        }
        if (ACTION_HINT.matcher(name).find()) {
            return false;
        }
        if (LOCATE_HINT.matcher(text).find()) {
            return true;
        }
        return name.length() <= 20 && text.replaceAll("\\s", "").length() <= 24
                && !NOT_A_NAME.matcher(name).find();
    }

    private static Integer dayOf(String text) {
        Matcher matcher = DAY_PATTERN.matcher(text);
        return matcher.find() ? chineseDay(matcher.group(1)) : null;
    }

    /** 去掉疑问词、天数和量词，剩下的当作要定位的名称 */
    private static String locateName(String text) {
        String value = text;
        value = value.replaceAll("帮我|请|麻烦|查询一下|查询|查一下|查查|看一下|看看|找一下|找找|告诉我|请问", "");
        value = value.replaceAll("第?[一二两三四五六七八九十两0-9]+天", "");
        value = value.replaceAll("在哪天|在哪儿|在哪里|在哪|哪一天|哪天|第几天|什么时候|什么时间|几点|有哪些|有什么|列出|列一下|位置在哪里|位置|是什么|吗|呢|一下|的", "");
        // 位置表达式的类型词（如「最后一个景点」）不能被当作通用后缀清洗掉
        String positionText = value.trim();
        if (POSITION_NAME.matcher(positionText).matches()) {
            return positionText;
        }
        value = value.replaceAll("(?:点位|景点|地方|点|条目|站点)$", "");
        value = value.replaceAll("(?:去|玩|停留|待)$", "");
        return value.trim();
    }

    private ItineraryAdjustResult adjustSingle(Long userId, Long itineraryId, Command command,
                                               boolean confirmed, ItineraryDetailVO detail) {
        ItineraryAdjustResult result = new ItineraryAdjustResult();
        String message = switch (command.action) {
            case RELAX_DAY -> relaxDay(userId, itineraryId, command.dayIndex, confirmed, result);
            case REMOVE_POINTS -> removePoints(userId, itineraryId, command.dayIndex,
                    command.count() == null ? 1 : command.count(), confirmed, result);
            case REPLAN -> replanLodging(detail, result);
            case LOCK -> lock(userId, itineraryId, command.itemId, command.locked, result);
            case REPLACE -> replace(userId, itineraryId, command.itemId, command.poiId, result);
            case DELETE -> throw new IllegalStateException("DELETE 走多片段执行器");
            case LOCK_NAME -> throw new IllegalStateException("LOCK_NAME 走多片段执行器");
            case ADD -> throw new IllegalStateException("ADD 走多片段执行器");
            case STAY, TRAVEL, TRAVEL_DAY, LODGING_TIME, ADD_DAY_ACTION, REMOVE_DAY_ACTION,
                    MOVE_ITEM, REMOVE_TYPE ->
                    throw new IllegalStateException(command.action + " 走多片段执行器");
            case REPLACE_NAME -> throw new IllegalStateException("REPLACE_NAME 走多片段执行器");
            case LOCATE -> throw new IllegalStateException("LOCATE 走多片段执行器");
        };
        result.setAction(command.action.name());
        result.setMessage(message);
        result.getResults().add(new ItineraryAdjustResult.Outcome(command.action.name(), message));
        return result;
    }

    private static int countOf(String value) {
        if (value == null || value.isBlank()) return 1;
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (NumberFormatException ignored) {
            return Math.max(1, RuleIntentParser.parseChineseNumber(value).intValue());
        }
    }

    private String relaxDay(Long userId, Long itineraryId, Integer dayIndex,
                            boolean confirmed, ItineraryAdjustResult result) {
        if (dayIndex == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请明确第几天，例如「第三天太赶」");
        }
        DayRelaxResult preview = itineraryService.relaxDay(userId, itineraryId, dayIndex, confirmed);
        result.setApplied(confirmed);
        result.setRequiresConfirmation(!confirmed);
        if (confirmed) result.setDetail(itineraryService.detail(userId, itineraryId));
        return confirmed
                ? String.format("已移除第 %d 天末尾 %d 个未锁定景点，并重算当天交通与总费用", dayIndex, preview.getItemIds().size())
                : String.format("准备移除第 %d 天末尾的未锁定景点：%s。确认后执行，餐饮、住宿和其他天不变。",
                dayIndex, String.join("、", preview.getPoiNames()));
    }

    /** 按数量移除当天末尾的未锁定景点；先预览，确认后才落库 */
    private String removePoints(Long userId, Long itineraryId, Integer dayIndex,
                                int count, boolean confirmed, ItineraryAdjustResult result) {
        if (dayIndex == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请明确第几天，例如「第二天删掉两个点位」");
        }
        DayRelaxResult preview = itineraryService.removeDayPoints(
                userId, itineraryId, dayIndex, count, confirmed);
        int actual = preview.getItemIds().size();
        String names = String.join("、", preview.getPoiNames());
        result.setApplied(confirmed);
        result.setRequiresConfirmation(!confirmed);
        if (confirmed) {
            result.setDetail(itineraryService.detail(userId, itineraryId));
            return String.format("已从第 %d 天移除 %d 个点位：%s，并重算当天交通与总费用",
                    dayIndex, actual, names);
        }
        StringBuilder message = new StringBuilder(
                String.format("准备从第 %d 天移除 %d 个点位：%s。", dayIndex, actual, names));
        if (actual < count) {
            message.append(String.format("当天只有 %d 个可删的未锁定景点。", actual));
        }
        message.append("回复「确认」执行；想删别的点位可以直接说名称。餐饮、住宿和其他天不变。");
        return message.toString();
    }

    private String replanLodging(ItineraryDetailVO detail, ItineraryAdjustResult result) {
        Map<String, Object> params = detail.getParams() == null ? Map.of() : detail.getParams();
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("days", detail.getDayCount());
        query.put("nights", detail.getNights());
        query.put("pace", detail.getPace());
        query.put("budgetLevel", detail.getBudgetLevel());
        if (detail.getBudgetAmount() != null) query.put("budgetAmount", detail.getBudgetAmount());
        query.put("companion", detail.getCompanion());
        query.put("interests", detail.getInterests());
        copyIfPresent(params, query, "dailyBudget", "mustVisitIds", "mustVisitByDay",
                "preferredTags", "strictTagFilter", "useAlns");
        // 价格优先时清空指定酒店，避免旧约束继续强制高价位住宿
        query.put("lodgingPreference", "cheap");
        result.setRequiresConfirmation(true);
        result.setReplanQuery(query);
        result.getWarnings().add("跨天住宿与每日路线需要整体重新规划，不能在原行程上直接换酒店。");
        return "已准备价格优先的住宿重规划条件。确认后将生成新行程，原行程不会被覆盖。";
    }

    private String lock(Long userId, Long itineraryId, Long itemId, boolean locked,
                        ItineraryAdjustResult result) {
        LockItemRequest request = new LockItemRequest();
        request.setLocked(locked);
        result.setApplied(true);
        result.setDetail(itineraryService.lockItem(userId, itineraryId, itemId, request));
        return locked ? "已设为必去点，后续重新规划会保留该景点" : "已取消必去点";
    }

    private String replace(Long userId, Long itineraryId, Long itemId, Long poiId,
                           ItineraryAdjustResult result) {
        ReplaceItemRequest request = new ReplaceItemRequest();
        request.setPoiId(poiId);
        result.setApplied(true);
        result.setDetail(itineraryService.replaceItem(userId, itineraryId, itemId, request));
        return "已替换景点，并重算当天交通与费用";
    }

    private String delete(Long userId, Long itineraryId, ItineraryItemResolver.Match match,
                          ItineraryAdjustResult result) {
        result.setApplied(true);
        result.setDetail(itineraryService.deleteItem(userId, itineraryId, match.itemId()));
        return String.format("已从行程中移除「%s」（%s），可撤销。", match.poiName(), match.position());
    }

    /** 按名称设置或取消必去 */
    private String lockByName(Long userId, Long itineraryId, ItineraryItemResolver.Match match,
                              boolean locked, ItineraryAdjustResult result) {
        LockItemRequest request = new LockItemRequest();
        request.setLocked(locked);
        result.setApplied(true);
        result.setDetail(itineraryService.lockItem(userId, itineraryId, match.itemId(), request));
        return locked
                ? String.format("已把「%s」（%s）设为必去点，重新规划会保留。", match.poiName(), match.position())
                : String.format("已取消「%s」（%s）的必去标记，行程中仍保留。", match.poiName(), match.position());
    }

    private String updateStay(Long userId, Long itineraryId, ItineraryItemResolver.Match match,
                              int minutes, ItineraryAdjustResult result) {
        UpdateStayRequest request = new UpdateStayRequest();
        request.setStayMinutes(minutes);
        result.setApplied(true);
        result.setDetail(itineraryService.updateStay(userId, itineraryId, match.itemId(), request));
        return String.format("已把「%s」的停留时间改为 %d 分钟，并重算当天时刻与费用，可撤销。",
                match.poiName(), minutes);
    }

    private String updateTravelMode(Long userId, Long itineraryId, ItineraryItemResolver.Match match,
                                    String mode, ItineraryAdjustResult result) {
        result.setApplied(true);
        result.setDetail(itineraryService.updateTravelMode(userId, itineraryId, match.itemId(), mode));
        return String.format("已把到「%s」这段改为%s，并顺延当天时刻、重算费用，可撤销。",
                match.poiName(), modeLabel(mode));
    }

    private String updateLodgingTime(Long userId, Long itineraryId, ItineraryItemResolver.Match match,
                                     String clock, ItineraryAdjustResult result) {
        result.setApplied(true);
        result.setDetail(itineraryService.updateLodgingTime(userId, itineraryId, match.itemId(), clock));
        return String.format("已把「%s」的入住时间改为 %s。", match.poiName(), clock);
    }

    private List<ItineraryItemResolver.Match> lodgings(ItineraryDetailVO detail, Integer dayIndex) {
        return itemResolver.list(detail, dayIndex).stream()
                .filter(match -> "lodging".equals(match.itemType()))
                .toList();
    }

    private static boolean isFirstOfDay(ItineraryDetailVO detail, ItineraryItemResolver.Match match) {
        if (detail == null || detail.getDays() == null) return false;
        for (ItineraryDayVO day : detail.getDays()) {
            if (!match.dayIndex().equals(day.getDayIndex())) continue;
            return day.getItems() != null && !day.getItems().isEmpty()
                    && match.itemId().equals(day.getItems().get(0).getId());
        }
        return false;
    }

    private static ItineraryDayVO dayOf(ItineraryDetailVO detail, int dayIndex) {
        if (detail == null || detail.getDays() == null) return null;
        for (ItineraryDayVO day : detail.getDays()) {
            if (day.getDayIndex() != null && day.getDayIndex() == dayIndex) return day;
        }
        return null;
    }

    /** 按名称替换：源条目已定位，目标名称解析成 POI 后复用 replaceItem */
    private String replaceByPoi(Long userId, Long itineraryId, ItineraryItemResolver.Match source,
                                Poi target, String targetName, ItineraryAdjustResult result) {
        if (java.util.Objects.equals(source.poiId(), target.getId())) {
            return String.format("「%s」已经是「%s」，无需替换。", source.poiName(), target.getName());
        }
        ReplaceItemRequest request = new ReplaceItemRequest();
        request.setPoiId(target.getId());
        result.setApplied(true);
        result.setDetail(itineraryService.replaceItem(userId, itineraryId, source.itemId(), request));
        String displayName = target.getName() == null ? targetName : target.getName();
        return String.format("已把「%s」替换为「%s」，并重算当天交通与费用，可撤销。",
                source.poiName(), displayName);
    }

    /** 按 POI ID 替换（同名地点由用户选序号后调用） */
    private String replaceByPoiId(Long userId, Long itineraryId, ItineraryItemResolver.Match source,
                                  Long poiId, String targetName, ItineraryAdjustResult result) {
        if (java.util.Objects.equals(source.poiId(), poiId)) {
            return String.format("「%s」已经是「%s」，无需替换。", source.poiName(), targetName);
        }
        ReplaceItemRequest request = new ReplaceItemRequest();
        request.setPoiId(poiId);
        result.setApplied(true);
        result.setDetail(itineraryService.replaceItem(userId, itineraryId, source.itemId(), request));
        return String.format("已把「%s」替换为「%s」，并重算当天交通与费用，可撤销。",
                source.poiName(), targetName);
    }

    /** 把 POI 加到指定天，afterItemId 为空时追加到末尾 */
    private String addPoint(Long userId, Long itineraryId, int day, Long poiId, String poiName,
                            Long afterItemId, String afterName, ItineraryAdjustResult result) {
        AddItemRequest request = new AddItemRequest();
        request.setDayIndex(day);
        request.setPoiId(poiId);
        request.setAfterItemId(afterItemId);
        result.setApplied(true);
        result.setDetail(itineraryService.addItem(userId, itineraryId, request));
        return afterItemId == null
                ? String.format("已把「%s」加到第 %d 天末尾，并重算当天交通与费用，可撤销。", poiName, day)
                : String.format("已把「%s」加到第 %d 天「%s」之后，并重算当天交通与费用，可撤销。",
                        poiName, day, afterName);
    }

    private void fillChoices(ItineraryAdjustResult result, List<ItineraryItemResolver.Match> matches) {
        fillChoices(result, matches, 0);
    }

    private void fillChoices(ItineraryAdjustResult result, List<ItineraryItemResolver.Match> matches, int page) {
        List<ItineraryItemResolver.Match> pageMatches = pageSlice(matches, page);
        result.setChoiceTotal(matches.size());
        result.setHasMoreChoices(page * CHOICE_PAGE_SIZE + pageMatches.size() < matches.size());
        for (int i = 0; i < pageMatches.size(); i++) {
            ItineraryItemResolver.Match match = pageMatches.get(i);
            ItineraryAdjustResult.Choice choice = new ItineraryAdjustResult.Choice();
            choice.setIndex(i + 1);
            choice.setItemId(match.itemId());
            choice.setDayIndex(match.dayIndex());
            choice.setName(match.poiName());
            choice.setItemType(match.itemType());
            choice.setLabel(match.label());
            result.getCandidates().add(choice);
        }
    }

    /** 目标 POI 命中多个地点时，按序号让用户选 */
    private void fillPoiChoices(ItineraryAdjustResult result, List<Poi> pois) {
        fillPoiChoices(result, pois, 0);
    }

    private void fillPoiChoices(ItineraryAdjustResult result, List<Poi> pois, int page) {
        List<Poi> pagePois = pageSlice(pois, page);
        result.setChoiceTotal(pois.size());
        result.setHasMoreChoices(page * CHOICE_PAGE_SIZE + pagePois.size() < pois.size());
        for (int i = 0; i < pagePois.size(); i++) {
            Poi poi = pagePois.get(i);
            ItineraryAdjustResult.Choice choice = new ItineraryAdjustResult.Choice();
            choice.setIndex(i + 1);
            choice.setPoiId(poi.getId());
            choice.setName(poi.getName());
            choice.setItemType("poi");
            choice.setLabel(poiLabel(poi));
            result.getCandidates().add(choice);
        }
    }

    /** 用暂存的候选快照分页展示，避免重新查库导致顺序漂移 */
    private void fillPoiOptions(ItineraryAdjustResult result,
                                List<AssistantPendingChoice.PoiOption> options, int page) {
        List<AssistantPendingChoice.PoiOption> pageOptions = pageSlice(options, page);
        result.setChoiceTotal(options.size());
        result.setHasMoreChoices(page * CHOICE_PAGE_SIZE + pageOptions.size() < options.size());
        for (int i = 0; i < pageOptions.size(); i++) {
            AssistantPendingChoice.PoiOption option = pageOptions.get(i);
            ItineraryAdjustResult.Choice choice = new ItineraryAdjustResult.Choice();
            choice.setIndex(i + 1);
            choice.setPoiId(option.getId());
            choice.setName(option.getName());
            choice.setItemType("poi");
            choice.setLabel(option.getLabel());
            result.getCandidates().add(choice);
        }
    }

    /** 候选分页：每页最多 8 个，页码从 0 开始 */
    static <T> List<T> pageSlice(List<T> all, int page) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        int from = Math.min(Math.max(page, 0) * CHOICE_PAGE_SIZE, all.size());
        int to = Math.min(from + CHOICE_PAGE_SIZE, all.size());
        return all.subList(from, to);
    }

    private static String poiLabel(Poi poi) {
        StringBuilder label = new StringBuilder(poi.getName() == null ? "未知地点" : poi.getName());
        String area = poi.getAdname() != null && !poi.getAdname().isBlank()
                ? poi.getAdname() : poi.getBusinessArea();
        if (area != null && !area.isBlank()) label.append(" · ").append(area);
        if (poi.getCategoryL2() != null && !poi.getCategoryL2().isBlank()) {
            label.append(" · ").append(poi.getCategoryL2());
        }
        if (poi.getAvgCost() != null && poi.getAvgCost().compareTo(BigDecimal.ZERO) > 0) {
            label.append(" · ¥").append(poi.getAvgCost().stripTrailingZeros().toPlainString());
        }
        return label.toString();
    }

    private void storePendingForPoi(Long userId, Long itineraryId, List<String> remaining, Integer dayIndex,
                                    String action, Long itemId, List<Poi> pois, String anchorName,
                                    String targetName) {
        AssistantPendingChoice pending = new AssistantPendingChoice();
        pending.setRemaining(new ArrayList<>(remaining));
        if (itemId != null) {
            pending.setCandidateItemIds(new ArrayList<>(List.of(itemId)));
        }
        pending.setCandidatePoiIds(pois.stream().map(Poi::getId).toList());
        pending.setCandidatePois(pois.stream().map(poi -> {
            AssistantPendingChoice.PoiOption option = new AssistantPendingChoice.PoiOption();
            option.setId(poi.getId());
            option.setName(poi.getName());
            option.setLabel(poiLabel(poi));
            return option;
        }).toList());
        pending.setAction(action);
        pending.setTargetName(anchorName);
        pending.setReplacementName(targetName);
        pending.setDayIndex(dayIndex);
        savePending(userId, itineraryId, pending);
    }

    private void storePending(Long userId, Long itineraryId, List<String> remaining, Integer dayIndex,
                              String targetName, List<ItineraryItemResolver.Match> matches, String action,
                              String replacementName) {
        AssistantPendingChoice pending = new AssistantPendingChoice();
        pending.setRemaining(new ArrayList<>(remaining));
        pending.setCandidateItemIds(matches.stream().map(ItineraryItemResolver.Match::itemId).toList());
        pending.setTargetName(targetName);
        pending.setAction(action);
        pending.setReplacementName(replacementName);
        pending.setDayIndex(dayIndex);
        savePending(userId, itineraryId, pending);
    }

    private void storePendingForAdd(Long userId, Long itineraryId, List<String> remaining, Integer dayIndex,
                                    String anchorName, List<ItineraryItemResolver.Match> matches,
                                    Long poiId, String poiName) {
        AssistantPendingChoice pending = new AssistantPendingChoice();
        pending.setRemaining(new ArrayList<>(remaining));
        pending.setCandidateItemIds(matches.stream().map(ItineraryItemResolver.Match::itemId).toList());
        pending.setTargetName(anchorName);
        pending.setAction("ADD");
        pending.setReplacementName(poiName);
        pending.setTargetPoiId(poiId);
        pending.setDayIndex(dayIndex);
        savePending(userId, itineraryId, pending);
    }

    private void storePendingForNumber(Long userId, Long itineraryId, List<String> remaining, Integer dayIndex,
                                       String targetName, List<ItineraryItemResolver.Match> matches,
                                       String action, Integer number) {
        AssistantPendingChoice pending = new AssistantPendingChoice();
        pending.setRemaining(new ArrayList<>(remaining));
        pending.setCandidateItemIds(matches.stream().map(ItineraryItemResolver.Match::itemId).toList());
        pending.setTargetName(targetName);
        pending.setAction(action);
        pending.setNumber(number);
        pending.setDayIndex(dayIndex);
        savePending(userId, itineraryId, pending);
    }

    private void savePending(Long userId, Long itineraryId, AssistantPendingChoice pending) {
        try {
            if (pending.getBatchId() == null) {
                pending.setBatchId(itineraryService.currentUndoBatchId());
            }
            redisTemplate.opsForValue().set(pendingKey(userId, itineraryId),
                    objectMapper.writeValueAsString(pending), PENDING_TTL);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.SERVER_ERROR, "保存选择状态失败，请重新发送指令");
        }
    }

    private static String pendingKey(Long userId, Long itineraryId) {
        return PENDING_PREFIX + userId + ":" + itineraryId;
    }

    private static BizException unsupported(String segment) {
        return new BizException(ErrorCode.INVALID_PARAM,
                String.format("暂不支持「%s」。可以说得更具体一些，例如「第2天有哪些点」「西湖在哪天」"
                                + "「西湖必去」「把西湖换成灵隐寺」「第二天删掉两个点位」",
                        segment.trim()));
    }

    private static void copyIfPresent(Map<String, Object> source, Map<String, Object> target, String... keys) {
        for (String key : keys) {
            if (source.get(key) != null) target.put(key, source.get(key));
        }
    }

    private static Long positive(String value) {
        try {
            long number = Long.parseLong(value);
            if (number > 0) return number;
        } catch (NumberFormatException ignored) {
            // 不猜测超大数字对应的对象
        }
        throw new BizException(ErrorCode.INVALID_PARAM, "指令中的 ID 必须为正整数");
    }

    private static Integer chineseDay(String value) {
        if (value.equals("两")) return 2;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return RuleIntentParser.parseChineseNumber(value).intValue();
        }
    }

    enum Action {
        RELAX_DAY, REMOVE_POINTS, REMOVE_TYPE, REPLAN, LOCK, LOCK_NAME, REPLACE, REPLACE_NAME, LOCATE,
        DELETE, ADD, STAY, TRAVEL, TRAVEL_DAY, LODGING_TIME, ADD_DAY_ACTION, REMOVE_DAY_ACTION, MOVE_ITEM
    }

    record Command(Action action, Integer dayIndex, Long itemId, Long poiId, Boolean locked, Integer count,
                   String targetName, String replacementName) {

        Command withDay(Integer day) {
            return new Command(action, day, itemId, poiId, locked, count, targetName, replacementName);
        }
    }

    /** 位置 + 类型；itemType 为 null 表示不限景点/餐饮 */
    record PositionSpec(int position, String itemType) {
    }
}
