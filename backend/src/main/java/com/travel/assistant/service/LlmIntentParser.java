package com.travel.assistant.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.client.LlmClient;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 模型只补全结构化槽位，输出仍受行程参数白名单约束 */
@Component
public class LlmIntentParser {

    private static final Logger log = LoggerFactory.getLogger(LlmIntentParser.class);
    private static final Set<String> PACES = Set.of("relaxed", "moderate", "packed");
    private static final Set<String> COMPANIONS = Set.of("solo", "couple", "family", "friends");
    private static final Set<String> BUDGET_LEVELS = Set.of("low", "medium", "high");
    private static final Set<String> LODGING = Set.of("reuse", "cheap", "auto");
    private static final Set<String> INTERESTS = Set.of("风景名胜", "餐饮服务", "科教文化服务", "购物服务", "住宿服务");
    private static final Set<String> TAGS = Set.of("自然风光", "名山丘陵", "名山大川", "湖泊河流", "湿地公园", "森林公园", "森林草原");
    private static final Set<String> BUDGET_SCOPES = Set.of("total", "per_person");
    private static final Set<String> CONSTRAINTS = Set.of("no_hiking", "crowd_free", "indoor_first",
            "noon_rest", "photo_spot", "quiet_lodging", "elderly", "toddler");
    private final LlmClient llmClient;
    private final ObjectMapper objectMapper;

    public LlmIntentParser(LlmClient llmClient, ObjectMapper objectMapper) {
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
    }

    public boolean enhance(IntentParseRequest request, IntentResult result) {
        try {
            String content = llmClient.complete(prompt(request.getText()));
            if (content == null) return false;
            String json = content.trim();
            if (json.startsWith("```")) {
                json = json.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
            }
            JsonNode slots = objectMapper.readTree(json).path("slots");
            if (!slots.isObject()) return false;
            // 仅住宿便宜不能被模型扩大成整体低预算，预算须有明确表达
            boolean budgetMentioned = request.getText().matches("(?s).*(预算|花费|费用|总额|经济|太贵|豪华|高端|省钱|不差钱).*");
            applyWhitelist(slots, result.getSlots(), result.getWarnings(), budgetMentioned);
            result.setSource("llm");
            result.setConfidence(Math.min(0.95, result.getConfidence() + 0.1));
            return true;
        } catch (Exception e) {
            log.warn("智能助手模型解析回落规则：{}", e.getClass().getSimpleName());
            return false;
        }
    }

    private String prompt(String text) {
        return """
                把下面的旅行需求解析为 JSON。只输出 {"slots":{...}}，不要生成景点或行程。
                字段与合法值：
                days(1-15整数), nights(0-15整数), pace(relaxed/moderate/packed),
                budgetLevel(low/medium/high), budgetAmount(数字), budgetScope(total=总预算/per_person=人均),
                companion(solo/couple/family/friends), childAge(0-17整数),
                interests(数组，仅风景名胜/餐饮服务/科教文化服务/购物服务/住宿服务),
                preferredTags(数组，仅自然风光/名山丘陵/名山大川/湖泊河流/湿地公园/森林公园/森林草原),
                avoidTags(数组，取值同上，表示想避开的标签),
                constraints(数组，仅no_hiking/crowd_free/indoor_first/noon_rest/photo_spot/quiet_lodging/elderly/toddler),
                lodgingPreference(reuse/cheap/auto), startDate(yyyy-MM-dd), dateHint(相对日期原文，如「下周末」),
                departureCity(出发城市，如「上海」)。
                无法识别的字段填 null 或空数组，不要猜测。孩子/老人属于 family，省钱住宿属于 cheap。
                用户说「人均/每人」时 budgetScope=per_person；只说「预算」时 budgetScope=total。
                「别爬山/不登山」写入 avoidTags=名山丘陵 和 constraints=no_hiking；
                「人少/避开人流」写入 constraints=crowd_free；「室内」indoor_first；「午休」noon_rest；
                「拍照/出片」photo_spot；「住得安静」quiet_lodging。
                旅行需求：%s
                """.formatted(text);
    }

    private void applyWhitelist(JsonNode source, IntentSlots target, List<String> warnings, boolean budgetMentioned) {
        Integer days = intInRange(source, "days", 1, 15, warnings);
        if (days != null) target.setDays(days);
        Integer nights = intInRange(source, "nights", 0, 15, warnings);
        if (nights != null) target.setNights(nights);
        String pace = enumValue(source, "pace", PACES, warnings);
        if (pace != null) target.setPace(pace);
        if (budgetMentioned) {
            String budgetLevel = enumValue(source, "budgetLevel", BUDGET_LEVELS, warnings);
            if (budgetLevel != null) target.setBudgetLevel(budgetLevel);
            BigDecimal budgetAmount = positiveAmount(source, warnings);
            if (budgetAmount != null) target.setBudgetAmount(budgetAmount);
        }
        String budgetScope = enumValue(source, "budgetScope", BUDGET_SCOPES, warnings);
        if (budgetScope != null) target.setBudgetScope(budgetScope);
        String companion = enumValue(source, "companion", COMPANIONS, warnings);
        if (companion != null) target.setCompanion(companion);
        Integer childAge = intInRange(source, "childAge", 0, 17, warnings);
        if (childAge != null) target.setChildAge(childAge);
        String lodging = enumValue(source, "lodgingPreference", LODGING, warnings);
        if (lodging != null) target.setLodgingPreference(lodging);
        if (source.path("interests").isArray()) target.setInterests(filteredList(source, "interests", INTERESTS, warnings));
        if (source.path("preferredTags").isArray()) target.setPreferredTags(filteredList(source, "preferredTags", TAGS, warnings));
        filteredList(source, "avoidTags", TAGS, warnings).forEach(tag -> {
            if (!target.getAvoidTags().contains(tag)) target.getAvoidTags().add(tag);
        });
        filteredList(source, "constraints", CONSTRAINTS, warnings).forEach(code -> {
            if (!target.getConstraints().contains(code)) target.getConstraints().add(code);
        });
        String departureCity = text(source, "departureCity");
        if (departureCity != null) target.setDepartureCity(departureCity);
        String dateHint = text(source, "dateHint");
        if (dateHint != null) target.setDateHint(dateHint);
        String startDate = text(source, "startDate");
        if (startDate != null) {
            try {
                target.setStartDate(LocalDate.parse(startDate));
            } catch (RuntimeException e) {
                warnings.add("出行日期格式无法识别，请手动确认");
            }
        }
    }

    private Integer intInRange(JsonNode source, String field, int min, int max, List<String> warnings) {
        JsonNode value = source.path(field);
        if (value.isNull() || value.isMissingNode()) return null;
        if (value.isInt() && value.asInt() >= min && value.asInt() <= max) return value.asInt();
        warnings.add(field + " 的值不在支持范围内，已忽略");
        return null;
    }

    private String enumValue(JsonNode source, String field, Set<String> allowed, List<String> warnings) {
        JsonNode value = source.path(field);
        if (value.isNull() || value.isMissingNode()) return null;
        String candidate = value.asText();
        if (allowed.contains(candidate)) return candidate;
        if (candidate.equals("child") && field.equals("companion")) return "family";
        if (candidate.equals("budget") && field.equals("lodgingPreference")) return "cheap";
        warnings.add(field + " 的值无法识别，已忽略");
        return null;
    }

    private BigDecimal positiveAmount(JsonNode source, List<String> warnings) {
        JsonNode value = source.path("budgetAmount");
        if (value.isNull() || value.isMissingNode()) return null;
        try {
            BigDecimal amount = value.decimalValue();
            if (amount.signum() > 0 && amount.compareTo(BigDecimal.valueOf(100000)) <= 0) return amount;
        } catch (RuntimeException ignored) {
            // 统一进入非法值提示
        }
        warnings.add("budgetAmount 超出支持范围，已忽略");
        return null;
    }

    private List<String> filteredList(JsonNode source, String field, Set<String> allowed, List<String> warnings) {
        JsonNode value = source.path(field);
        if (value.isNull() || value.isMissingNode()) return new ArrayList<>();
        if (!value.isArray()) {
            warnings.add(field + " 格式无法识别，已忽略");
            return new ArrayList<>();
        }
        Set<String> result = new LinkedHashSet<>();
        for (JsonNode item : value) {
            String candidate = item.asText();
            if (allowed.contains(candidate)) result.add(candidate);
            else warnings.add(field + " 中有不支持的类别，已忽略");
        }
        int max = field.equals("interests") ? 5 : allowed.size();
        return new ArrayList<>(result).subList(0, Math.min(max, result.size()));
    }

    private String text(JsonNode source, String field) {
        JsonNode value = source.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }
}
