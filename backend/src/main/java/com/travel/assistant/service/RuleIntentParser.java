package com.travel.assistant.service;

import com.travel.assistant.dto.Clarification;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 词典 + 正则规则解析，作为大模型不可用时的稳定兜底 */
@Component
public class RuleIntentParser implements IntentParser {

    private static final Pattern DAYS_NIGHTS = Pattern.compile("([一二两三四五六七八九十两0-9]+)天(?:[，,]?([一二两三四五六七八九十两0-9]+)晚)?");
    private static final Pattern DAYS_ONLY = Pattern.compile("([一二两三四五六七八九十两0-9]+)天|([一二两三四五六七八九十两0-9]+)日游");
    private static final Pattern NIGHTS_ONLY = Pattern.compile("([一二两三四五六七八九十两0-9]+)晚");
    private static final Pattern BUDGET = Pattern.compile("(?:预算|花费|费用|总额)[^0-9一二两三四五六七八九十百千万]{0,4}([0-9]+(?:\\.[0-9]+)?|[一二两三四五六七八九十百千万]+)\\s*(?:元|块|块人民币|人民币)?");
    private static final Pattern PER_PERSON_BUDGET = Pattern.compile("(?:人均|每人|平均每人)[^0-9一二两三四五六七八九十百千万]{0,6}([0-9]+(?:\\.[0-9]+)?|[一二两三四五六七八九十百千万]+)\\s*(?:元|块)?");
    private static final Pattern DATE = Pattern.compile("(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})日?");
    private static final Pattern WEEKDAY = Pattern.compile("(本|这|下)?(?:周|星期|礼拜)([一二三四五六日天1-7])");
    private static final Pattern DEPARTURE = Pattern.compile("从([\\u4e00-\\u9fa5]{2,6}?)(?:出发|过来|到|来|飞|坐车|开车)");
    private static final Pattern CHILD_AGE = Pattern.compile("([0-9一二两三四五六七八九十]{1,3})\\s*岁");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MM-dd");
    private static final Set<String> NOT_CITIES = Set.of("家里", "家", "酒店", "民宿", "公司", "学校", "机场", "车站", "这里", "那里", "单位");
    private static final List<String> QUIET_LODGING_WORDS = List.of(
            "住得安静", "住宿安静", "安静住宿", "安静的酒店", "酒店安静", "住安静", "安静点住");

    private final CityScopeGuard cityScopeGuard;
    private final Clock clock;

    @Autowired
    public RuleIntentParser(CityScopeGuard cityScopeGuard) {
        this(cityScopeGuard, Clock.systemDefaultZone());
    }

    /** 测试可注入固定时钟，避免相对日期用例跨天波动 */
    RuleIntentParser(CityScopeGuard cityScopeGuard, Clock clock) {
        this.cityScopeGuard = cityScopeGuard;
        this.clock = clock;
    }

    @Override
    public IntentResult parse(IntentParseRequest request) {
        String text = normalize(request.getText());
        IntentSlots slots = new IntentSlots();
        List<String> warnings = new ArrayList<>();
        extractDuration(text, slots);
        extractPace(text, slots);
        extractCompanion(text, slots);
        extractInterests(text, slots);
        extractBudget(text, slots, warnings);
        extractDate(text, slots);
        extractDeparture(text, slots);
        extractLodging(text, slots);
        extractConstraints(text, slots, warnings);

        String cityWarning = cityScopeGuard.warning(text);
        if (cityWarning != null) {
            warnings.add(0, cityWarning);
        }

        IntentResult result = new IntentResult();
        result.setSlots(slots);
        result.setWarnings(warnings);
        result.setSource("rule");
        result.setConfidence(calculateConfidence(slots));
        applyDerived(result, cityWarning != null);
        return result;
    }

    /** 模型补全后重新推导日期、缺失项与回显，规则与模型共用同一套口径 */
    public void refresh(IntentResult result) {
        boolean outOfScope = result.getWarnings() != null
                && result.getWarnings().stream().anyMatch(w -> w.contains("暂不支持"));
        applyDerived(result, outOfScope);
    }

    /** 统一的派生逻辑：能力映射、结束日期、标签去冲突、语义化追问、回显 */
    private void applyDerived(IntentResult result, boolean outOfScope) {
        IntentSlots slots = result.getSlots();
        applyConstraintCapabilities(result);
        if (slots.getStartDate() != null && slots.getDays() != null) {
            slots.setEndDate(slots.getStartDate().plusDays(slots.getDays() - 1));
        }
        slots.getPreferredTags().removeAll(slots.getAvoidTags());

        List<String> missing = new ArrayList<>();
        List<Clarification> clarifications = new ArrayList<>();
        if (slots.getDays() == null) {
            missing.add("days");
            clarifications.add(new Clarification("days", "计划玩几天？", List.of(
                    option("1 天", "1"), option("2 天", "2"), option("3 天", "3"), option("5 天", "5"))));
        }
        if (slots.getPace() == null) {
            missing.add("pace");
            clarifications.add(new Clarification("pace", "节奏想怎么安排？", List.of(
                    option("轻松一点", "relaxed"), option("节奏适中", "moderate"), option("尽量多逛", "packed"))));
        }
        if (slots.getCompanion() == null) {
            missing.add("companion");
            clarifications.add(new Clarification("companion", "和谁一起？", List.of(
                    option("独自", "solo"), option("情侣", "couple"), option("带家人", "family"), option("朋友", "friends"))));
        }
        result.setMissing(missing);
        result.setClarifications(clarifications);
        result.setUnderstood(understood(slots, outOfScope));
        result.setNeedsConfirm(result.getConfidence() < 0.6);
    }

    /** 软约束落到已有能力上；没有数据支撑的必须留下明确提示 */
    private void applyConstraintCapabilities(IntentResult result) {
        IntentSlots slots = result.getSlots();
        List<String> constraints = slots.getConstraints();
        List<String> warnings = result.getWarnings();
        if (constraints.contains("no_hiking") && !slots.getAvoidTags().contains("名山丘陵")) {
            slots.getAvoidTags().add("名山丘陵");
        }
        if (constraints.contains("indoor_first") && !slots.getInterests().contains("科教文化服务")) {
            slots.getInterests().add("科教文化服务");
        }
        if ((constraints.contains("elderly") || constraints.contains("toddler")) && slots.getCompanion() == null) {
            slots.setCompanion("family");
        }
        if ((constraints.contains("elderly") || constraints.contains("toddler") || constraints.contains("noon_rest"))
                && slots.getPace() == null) {
            slots.setPace("relaxed");
        }
        if (constraints.contains("no_hiking")) {
            ensureWarning(warnings, "已排除山类景点", "已排除山类景点（名山丘陵），不会安排爬山行程");
        }
        if (constraints.contains("crowd_free")) {
            ensureWarning(warnings, "实时人流", "暂无实时人流数据，已优先自然类点位，无法保证现场人少");
        }
        if (constraints.contains("quiet_lodging")) {
            ensureWarning(warnings, "住宿安静", "住宿安静程度暂无数据，已尽量避开临街与喧闹片区，无法完全保证");
        }
        if (constraints.contains("indoor_first")) {
            ensureWarning(warnings, "室内文化场馆", "已优先室内文化场馆；场馆预约与开放时间请以现场为准");
        }
        if (constraints.contains("noon_rest")) {
            ensureWarning(warnings, "午休", "行程不会固定卡住午休时段，已降低节奏并预留中午空档");
        }
        if (constraints.contains("photo_spot")) {
            ensureWarning(warnings, "拍照机位", "拍照机位与出片效果暂无数据，无法专门保证");
        }
        if (constraints.contains("elderly")) {
            ensureWarning(warnings, "长辈出行", "已按长辈出行降低强度；无障碍与台阶信息暂无数据");
        }
        if (constraints.contains("toddler")) {
            ensureWarning(warnings, "儿童出行", "已按儿童出行降低强度；母婴室与儿童设施信息暂无数据");
        }
    }

    private static void ensureWarning(List<String> warnings, String marker, String text) {
        if (warnings.stream().noneMatch(w -> w.contains(marker))) {
            warnings.add(text);
        }
    }

    /** 全角转半角并统一中文标点，避免大小写和标点影响规则命中 */
    static String normalize(String text) {
        if (text == null) return "";
        StringBuilder value = new StringBuilder();
        for (char ch : text.trim().toCharArray()) {
            if (ch >= 0xFF10 && ch <= 0xFF19) {
                value.append((char) (ch - 0xFEE0));
            } else if (ch == '，' || ch == '。' || ch == '；' || ch == '：') {
                value.append(',');
            } else {
                value.append(ch);
            }
        }
        return value.toString();
    }

    private void extractDuration(String text, IntentSlots slots) {
        Matcher matcher = DAYS_NIGHTS.matcher(text);
        if (matcher.find()) {
            slots.setDays(parseInt(matcher.group(1)));
            if (matcher.group(2) != null) slots.setNights(parseInt(matcher.group(2)));
            return;
        }
        matcher = DAYS_ONLY.matcher(text);
        if (matcher.find()) slots.setDays(parseInt(matcher.group(1) != null ? matcher.group(1) : matcher.group(2)));
        matcher = NIGHTS_ONLY.matcher(text);
        if (matcher.find()) slots.setNights(parseInt(matcher.group(1)));
        if (slots.getDays() != null && slots.getDays() > 15) {
            slots.setDays(null);
        }
        if (slots.getNights() != null && slots.getNights() > 15) {
            slots.setNights(null);
        }
    }

    private void extractPace(String text, IntentSlots slots) {
        // 「住得安静」说的是住宿，不是节奏，避免误判成轻松
        boolean quietLodging = containsAny(text, QUIET_LODGING_WORDS.toArray(String[]::new));
        if (!quietLodging && containsAny(text, "不想太赶", "别太赶", "不要太赶", "慢慢逛", "轻松", "悠闲", "安静", "慢慢玩",
                "别安排太满", "不要安排太满", "别排太满", "安排松一点")) {
            slots.setPace("relaxed");
        } else if (containsAny(text, "特种兵", "尽量多逛", "多安排", "紧凑", "多玩几个", "打卡多")) {
            slots.setPace("packed");
        } else if (containsAny(text, "节奏正常", "适中", "不紧不慢")) {
            slots.setPace("moderate");
        }
    }

    private void extractCompanion(String text, IntentSlots slots) {
        if (containsAny(text, "带孩子", "带娃", "带小孩", "小孩", "一家三口", "一家人", "带家人", "亲子",
                "带父母", "带爸妈", "老人", "长辈", "宝宝", "儿童")) {
            slots.setCompanion("family");
        } else if (containsAny(text, "情侣", "和对象", "跟对象", "女朋友", "男朋友", "蜜月", "两个人", "俩人", "夫妻")) {
            slots.setCompanion("couple");
        } else if (containsAny(text, "一个人", "独自", "单人", "自己玩", "solo")) {
            slots.setCompanion("solo");
        } else if (containsAny(text, "朋友", "同学", "同事", "一群人", "结伴")) {
            slots.setCompanion("friends");
        }
    }

    private void extractInterests(String text, IntentSlots slots) {
        Set<String> interests = new LinkedHashSet<>();
        if (containsAny(text, "山", "水", "湖", "自然", "风景", "公园", "湿地", "森林", "江边", "河边", "看海", "赏花", "安静的景点")) {
            interests.add("风景名胜");
        }
        if (containsAny(text, "吃", "美食", "餐厅", "杭帮菜", "小吃", "餐饮", "夜市")) interests.add("餐饮服务");
        if (containsAny(text, "博物馆", "文化", "历史", "古迹", "寺庙", "道观", "科技馆", "展览", "研学", "室内", "人文")) {
            interests.add("科教文化服务");
        }
        if (containsAny(text, "购物", "商场", "逛街", "买东", "商业街")) interests.add("购物服务");
        if (containsAny(text, "住酒店", "住宿", "度假酒店", "民宿")) interests.add("住宿服务");
        slots.setInterests(new ArrayList<>(interests));

        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(text, "安静", "人少", "自然", "风景", "山", "水", "湖", "湿地", "森林", "公园")) tags.add("自然风光");
        if (containsAny(text, "山", "登山", "山峰", "丘陵")) tags.add("名山丘陵");
        if (containsAny(text, "湖", "河", "江", "溪", "水", "海边")) tags.add("湖泊河流");
        if (containsAny(text, "湿地")) tags.add("湿地公园");
        if (containsAny(text, "森林", "森林公园")) tags.add("森林公园");
        slots.setPreferredTags(new ArrayList<>(tags));
    }

    private void extractBudget(String text, IntentSlots slots, List<String> warnings) {
        // 人均口径不能当成总预算，否则会把 500 人/人误判成总预算上限
        Matcher perPerson = PER_PERSON_BUDGET.matcher(text);
        if (perPerson.find()) {
            BigDecimal amount = parseAmount(perPerson.group(1));
            if (validAmount(amount)) {
                slots.setBudgetAmount(amount);
                slots.setBudgetScope("per_person");
                warnings.add("已记录人均预算 " + amount.toPlainString() + " 元/人；未提供人数，暂不设置总预算上限，请确认人数");
                return;
            }
        }
        Matcher matcher = BUDGET.matcher(text);
        if (matcher.find()) {
            BigDecimal amount = parseAmount(matcher.group(1));
            if (validAmount(amount)) {
                slots.setBudgetAmount(amount);
                slots.setBudgetScope("total");
                slots.setBudgetLevel(amount.compareTo(BigDecimal.valueOf(1000)) <= 0 ? "low"
                        : amount.compareTo(BigDecimal.valueOf(5000)) <= 0 ? "medium" : "high");
            } else {
                warnings.add("预算超出支持范围，请手动确认");
            }
            return;
        }
        if (containsAny(text, "经济一点", "经济游", "别太贵", "不要太贵", "预算便宜", "省钱", "低预算")) {
            slots.setBudgetLevel("low");
        } else if (containsAny(text, "预算充足", "豪华", "高端", "不差钱")) {
            slots.setBudgetLevel("high");
        } else if (containsAny(text, "中等预算", "预算适中")) {
            slots.setBudgetLevel("medium");
        }
    }

    private void extractLodging(String text, IntentSlots slots) {
        if (containsAny(text, "住便宜", "便宜住", "经济型", "住宿便宜", "酒店便宜", "少花住宿")) {
            slots.setLodgingPreference("cheap");
        } else if (containsAny(text, "少搬行李", "不换酒店", "不想换酒店", "不换住", "同一家酒店", "住同一", "减少换酒店")) {
            slots.setLodgingPreference("reuse");
        }
    }

    private void extractDate(String text, IntentSlots slots) {
        Matcher matcher = DATE.matcher(text);
        if (matcher.find()) {
            try {
                setDate(slots, LocalDate.of(Integer.parseInt(matcher.group(1)),
                        Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))), matcher.group());
            } catch (RuntimeException ignored) {
                // 非法日期不猜测，留待用户修正
            }
            return;
        }
        LocalDate today = LocalDate.now(clock);
        if (containsAny(text, "大后天")) {
            setDate(slots, today.plusDays(3), "大后天");
            return;
        }
        if (containsAny(text, "后天")) {
            setDate(slots, today.plusDays(2), "后天");
            return;
        }
        if (containsAny(text, "明天", "明日")) {
            setDate(slots, today.plusDays(1), "明天");
            return;
        }
        if (containsAny(text, "今天", "今日")) {
            setDate(slots, today, "今天");
            return;
        }
        if (containsAny(text, "下周末")) {
            setDate(slots, nextWeekday(today, 6, true), "下周末");
            return;
        }
        Matcher weekday = WEEKDAY.matcher(text);
        if (weekday.find()) {
            boolean nextWeek = "下".equals(weekday.group(1));
            setDate(slots, nextWeekday(today, weekdayValue(weekday.group(2)), nextWeek), weekday.group());
            return;
        }
        if (containsAny(text, "本周末", "这周末", "这个周末", "周末")) {
            setDate(slots, nextWeekday(today, 6, false), "周末");
        }
    }

    private void extractDeparture(String text, IntentSlots slots) {
        Matcher matcher = DEPARTURE.matcher(text);
        if (!matcher.find()) return;
        String city = matcher.group(1);
        if (city == null || city.isBlank() || NOT_CITIES.contains(city)
                || city.contains("杭州") || city.contains("西湖")) {
            return;
        }
        slots.setDepartureCity(city);
    }

    private void extractConstraints(String text, IntentSlots slots, List<String> warnings) {
        boolean noHiking = containsAny(text, "别爬山", "不爬山", "不想爬山", "不要爬山", "不登山", "别登山", "不想登山");
        if (noHiking) {
            if (!slots.getAvoidTags().contains("名山丘陵")) slots.getAvoidTags().add("名山丘陵");
            if (addConstraint(slots, "no_hiking")) warnings.add("已排除山类景点（名山丘陵），不会安排爬山行程");
        }
        boolean quietLodging = containsAny(text, QUIET_LODGING_WORDS.toArray(String[]::new));
        if (quietLodging && addConstraint(slots, "quiet_lodging")) {
            warnings.add("住宿安静程度暂无数据，已尽量避开临街与喧闹片区，无法完全保证");
        }
        if (containsAny(text, "不想人多", "不想去人多", "避开人多", "人多的地方", "人太多", "避开人流",
                "不想排队", "别太挤", "人少", "清静")) {
            if (addConstraint(slots, "crowd_free")) {
                if (slots.getPreferredTags().isEmpty()) slots.getPreferredTags().add("自然风光");
                warnings.add("暂无实时人流数据，已优先自然类点位，无法保证现场人少");
            }
        }
        if (containsAny(text, "室内", "怕晒", "下雨", "不想晒太阳")) {
            if (addConstraint(slots, "indoor_first")) {
                warnings.add("已优先室内文化场馆；场馆预约与开放时间请以现场为准");
            }
        }
        if (containsAny(text, "午休", "睡午觉", "中午休息", "中午要休")) {
            if (addConstraint(slots, "noon_rest")) {
                if (slots.getPace() == null) slots.setPace("relaxed");
                warnings.add("行程不会固定卡住午休时段，已降低节奏并预留中午空档");
            }
        }
        if (containsAny(text, "拍照", "出片", "打卡")) {
            if (addConstraint(slots, "photo_spot")) {
                warnings.add("拍照机位与出片效果暂无数据，无法专门保证");
            }
        }
        if (containsAny(text, "爸妈", "父母", "老人", "长辈", "爷爷", "奶奶", "外公", "外婆")) {
            if (addConstraint(slots, "elderly")) {
                if (slots.getCompanion() == null) slots.setCompanion("family");
                if (slots.getPace() == null) slots.setPace("relaxed");
                warnings.add("已按长辈出行降低强度；无障碍与台阶信息暂无数据");
            }
        }
        if (containsAny(text, "孩子", "小孩", "宝宝", "儿童")) {
            Integer age = extractChildAge(text);
            if (age != null) slots.setChildAge(age);
            if ((age != null || containsAny(text, "小孩", "宝宝", "儿童")) && addConstraint(slots, "toddler")) {
                if (slots.getCompanion() == null) slots.setCompanion("family");
                if (slots.getPace() == null) slots.setPace("relaxed");
                warnings.add("已按儿童出行降低强度；母婴室与儿童设施信息暂无数据");
            }
        }
    }

    private Integer extractChildAge(String text) {
        Matcher matcher = CHILD_AGE.matcher(text);
        if (!matcher.find()) return null;
        Integer age = parseInt(matcher.group(1));
        return age != null && age >= 0 && age <= 17 ? age : null;
    }

    private boolean addConstraint(IntentSlots slots, String code) {
        if (slots.getConstraints().contains(code)) return false;
        slots.getConstraints().add(code);
        return true;
    }

    private static LocalDate nextWeekday(LocalDate today, int target, boolean nextWeek) {
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1L);
        if (nextWeek) return monday.plusWeeks(1).plusDays(target - 1L);
        LocalDate candidate = monday.plusDays(target - 1L);
        return candidate.isBefore(today) ? candidate.plusWeeks(1) : candidate;
    }

    private static int weekdayValue(String value) {
        return switch (value) {
            case "一" -> 1;
            case "二" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "日", "天" -> 7;
            default -> Integer.parseInt(value);
        };
    }

    private static void setDate(IntentSlots slots, LocalDate date, String hint) {
        slots.setStartDate(date);
        slots.setDateHint(hint);
    }

    private static boolean validAmount(BigDecimal amount) {
        return amount != null && amount.signum() > 0
                && amount.compareTo(BigDecimal.valueOf(100000)) <= 0;
    }

    private static Clarification.Option option(String label, String value) {
        return new Clarification.Option(label, value);
    }

    private double calculateConfidence(IntentSlots slots) {
        int recognized = 0;
        if (slots.getDays() != null) recognized++;
        if (slots.getPace() != null) recognized++;
        if (slots.getBudgetLevel() != null || slots.getBudgetAmount() != null) recognized++;
        if (slots.getCompanion() != null) recognized++;
        if (!slots.getInterests().isEmpty()) recognized++;
        return Math.round((0.35 + recognized * 0.11) * 100.0) / 100.0;
    }

    private String understood(IntentSlots slots, boolean outOfScope) {
        if (outOfScope) return "暂时无法为目的地生成可靠的杭州行程";
        List<String> parts = new ArrayList<>();
        if (slots.getStartDate() != null) {
            String date = slots.getStartDate().format(SHORT_DATE);
            if (slots.getEndDate() != null) date += " 至 " + slots.getEndDate().format(SHORT_DATE);
            if (slots.getDateHint() != null && !slots.getDateHint().isBlank()) date += "（" + slots.getDateHint() + "）";
            parts.add(date);
        } else if (slots.getDateHint() != null) {
            parts.add(slots.getDateHint() + "出发");
        }
        if (slots.getDepartureCity() != null) parts.add("从" + slots.getDepartureCity() + "出发");
        if (slots.getDays() != null) {
            parts.add(slots.getNights() != null
                    ? slots.getDays() + " 天 " + slots.getNights() + " 晚"
                    : slots.getDays() + " 天");
        }
        if (slots.getCompanion() != null) {
            String companion = companionText(slots.getCompanion());
            if (slots.getChildAge() != null) companion += "（" + slots.getChildAge() + " 岁儿童）";
            parts.add(companion);
        }
        if (slots.getPace() != null) parts.add(paceText(slots.getPace()));
        if (slots.getBudgetAmount() != null) {
            String scope = "per_person".equals(slots.getBudgetScope()) ? "人均预算 " : "总预算 ";
            parts.add(scope + slots.getBudgetAmount().toPlainString() + " 元");
        } else if (slots.getBudgetLevel() != null) {
            parts.add(budgetText(slots.getBudgetLevel()));
        }
        if (!slots.getInterests().isEmpty()) parts.add(String.join("、", slots.getInterests()));
        if (!slots.getAvoidTags().isEmpty()) parts.add("避开" + String.join("、", slots.getAvoidTags()));
        if (!slots.getConstraints().isEmpty()) {
            List<String> labels = slots.getConstraints().stream().map(this::constraintText).distinct().toList();
            parts.add("要求 " + String.join("、", labels));
        }
        if (slots.getLodgingPreference() != null) parts.add(lodgingText(slots.getLodgingPreference()));
        return parts.isEmpty() ? "暂未识别到明确的行程条件" : "我理解成：" + String.join("，", parts);
    }

    private String paceText(String pace) {
        return switch (pace) {
            case "relaxed" -> "轻松慢游";
            case "packed" -> "紧凑多逛";
            default -> "节奏适中";
        };
    }

    private String companionText(String companion) {
        return switch (companion) {
            case "family" -> "亲子/家庭出行";
            case "couple" -> "情侣出行";
            case "friends" -> "朋友结伴";
            default -> "独自出行";
        };
    }

    private String budgetText(String level) {
        return switch (level) {
            case "low" -> "经济预算";
            case "high" -> "充足预算";
            default -> "中等预算";
        };
    }

    private String lodgingText(String value) {
        return value.equals("cheap") ? "优先经济型住宿" : "尽量固定住宿";
    }

    private String constraintText(String code) {
        return switch (code) {
            case "no_hiking" -> "不爬山";
            case "crowd_free" -> "避开人流";
            case "indoor_first" -> "室内优先";
            case "noon_rest" -> "需要午休";
            case "photo_spot" -> "想拍照出片";
            case "quiet_lodging" -> "住得安静";
            case "elderly" -> "有长辈";
            case "toddler" -> "有儿童";
            default -> code;
        };
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) return true;
        }
        return false;
    }

    private static BigDecimal parseAmount(String value) {
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ignored) {
            return parseChineseNumber(value);
        }
    }

    private static Integer parseInt(String value) {
        if (value.equals("两")) return 2;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return parseChineseNumber(value) == null ? null : parseChineseNumber(value).intValue();
        }
    }

    static BigDecimal parseChineseNumber(String value) {
        if (value == null || value.isEmpty()) return null;
        int total = 0;
        int number = 0;
        for (char ch : value.toCharArray()) {
            if (ch >= '0' && ch <= '9') {
                number = number * 10 + ch - '0';
                continue;
            }
            int digit = switch (ch) {
                case '一' -> 1;
                case '二', '两' -> 2;
                case '三' -> 3;
                case '四' -> 4;
                case '五' -> 5;
                case '六' -> 6;
                case '七' -> 7;
                case '八' -> 8;
                case '九' -> 9;
                default -> -1;
            };
            if (digit >= 0) {
                number = digit;
            } else if (ch == '十') {
                number = (number == 0 ? 1 : number) * 10;
            } else if (ch == '百') {
                number = (number == 0 ? 1 : number) * 100;
            } else if (ch == '千') {
                number = (number == 0 ? 1 : number) * 1000;
            } else if (ch == '万') {
                total += (number == 0 ? 1 : number) * 10000;
                number = 0;
            }
        }
        return BigDecimal.valueOf(total + number);
    }
}
