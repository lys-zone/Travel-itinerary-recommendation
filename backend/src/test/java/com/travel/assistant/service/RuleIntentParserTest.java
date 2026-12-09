package com.travel.assistant.service;

import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.assistant.dto.IntentSlots;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleIntentParserTest {

    private RuleIntentParser parser;

    @BeforeEach
    void setUp() {
        parser = new RuleIntentParser(new CityScopeGuard());
    }

    private IntentResult parse(String text) {
        IntentParseRequest request = new IntentParseRequest();
        request.setText(text);
        return parser.parse(request);
    }

    @Test
    void parsesNaturePaceAndOutOfScopeCity() {
        IntentResult result = parse("想去一个安静风景优美有山有水的地方，离上海40km左右，请给我安排衣食住行");
        IntentSlots slots = result.getSlots();
        assertEquals("relaxed", slots.getPace());
        assertTrue(slots.getInterests().contains("风景名胜"));
        assertTrue(slots.getPreferredTags().contains("自然风光"));
        assertTrue(result.getMissing().contains("days"));
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("上海")));
        assertEquals("rule", result.getSource());
    }

    @Test
    void parsesChineseDurationBudgetAndPace() {
        IntentResult result = parse("杭州两天一晚，预算800，别太赶");
        IntentSlots slots = result.getSlots();
        assertEquals(2, slots.getDays());
        assertEquals(1, slots.getNights());
        assertEquals(new BigDecimal("800"), slots.getBudgetAmount());
        assertEquals("relaxed", slots.getPace());
        assertFalse(result.getWarnings().stream().anyMatch(w -> w.contains("不支持")));
    }

    @Test
    void parsesFamilyAndCheapLodging() {
        IntentSlots slots = parse("带孩子去杭州玩三天，住便宜点").getSlots();
        assertEquals("family", slots.getCompanion());
        assertEquals(3, slots.getDays());
        assertEquals("cheap", slots.getLodgingPreference());
    }

    @Test
    void parsesPackedOneDayTrip() {
        IntentSlots slots = parse("特种兵一日游，尽量多逛").getSlots();
        assertEquals(1, slots.getDays());
        assertEquals("packed", slots.getPace());
    }

    @Test
    void vagueInputDoesNotInventSlots() {
        IntentResult result = parse("帮我安排一下");
        IntentSlots slots = result.getSlots();
        assertEquals(0, slots.getDays() == null ? 0 : slots.getDays());
        assertEquals(null, slots.getPace());
        assertEquals(null, slots.getCompanion());
        // 只追问真正影响规划的三项；预算和兴趣用表单默认值，不打扰用户
        assertTrue(result.getMissing().containsAll(java.util.List.of("days", "pace", "companion")));
        assertEquals(3, result.getClarifications().size());
        assertFalse(result.getMissing().contains("interests"));
        assertFalse(result.getMissing().contains("budget"));
    }

    @Test
    void departureCityIsNotTreatedAsDestination() {
        IntentResult result = parse("从上海出发去杭州玩两天");
        assertFalse(result.getWarnings().stream().anyMatch(w -> w.contains("上海")));
        assertEquals("上海", result.getSlots().getDepartureCity());
    }

    @Test
    void understandsParentsHikingAvoidanceAndQuietLodging() {
        IntentResult result = parse("下周末带爸妈去杭州，别爬山，住得安静点，两天一晚");
        IntentSlots slots = result.getSlots();
        assertEquals(2, slots.getDays());
        assertEquals(1, slots.getNights());
        assertEquals("family", slots.getCompanion());
        assertEquals("relaxed", slots.getPace());
        assertEquals("下周末", slots.getDateHint());
        assertNotNull(slots.getStartDate());
        assertTrue(slots.getAvoidTags().contains("名山丘陵"));
        assertFalse(slots.getPreferredTags().contains("名山丘陵"));
        assertTrue(slots.getConstraints().containsAll(
                java.util.List.of("elderly", "no_hiking", "quiet_lodging")));
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("安静")));
        assertTrue(result.getUnderstood().contains("避开"));
    }

    @Test
    void keepsPerPersonBudgetSeparateAndReportsSoftConstraints() {
        IntentResult result = parse("预算人均500，不想去人多的地方，最好能拍照出片");
        IntentSlots slots = result.getSlots();
        assertEquals(new BigDecimal("500"), slots.getBudgetAmount());
        assertEquals("per_person", slots.getBudgetScope());
        assertTrue(slots.getConstraints().containsAll(java.util.List.of("crowd_free", "photo_spot")));
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("人均")));
        assertTrue(result.getUnderstood().contains("人均预算"));
        assertFalse(result.getMissing().contains("interests"));
    }

    @Test
    void understandsChildAgeNoonRestAndIndoorFirst() {
        IntentResult result = parse("带五岁小孩，别安排太满，中午要午休，室内为主");
        IntentSlots slots = result.getSlots();
        assertEquals(5, slots.getChildAge());
        assertEquals("family", slots.getCompanion());
        assertEquals("relaxed", slots.getPace());
        assertTrue(slots.getConstraints().containsAll(
                java.util.List.of("toddler", "noon_rest", "indoor_first")));
        assertTrue(slots.getInterests().contains("科教文化服务"));
        assertEquals(java.util.List.of("days"), result.getMissing());
    }

    @Test
    void resolvesRelativeWeekdayAndDepartureWithFixedClock() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        RuleIntentParser fixed = new RuleIntentParser(new CityScopeGuard(), clock);
        IntentParseRequest request = new IntentParseRequest();
        request.setText("从上海过来，周六到，玩两天，不想换酒店");
        IntentResult result = fixed.parse(request);
        IntentSlots slots = result.getSlots();
        assertEquals(2, slots.getDays());
        assertEquals(LocalDate.of(2026, 12, 5), slots.getStartDate());
        assertEquals("上海", slots.getDepartureCity());
        assertEquals("reuse", slots.getLodgingPreference());
        assertFalse(result.getWarnings().stream().anyMatch(w -> w.contains("上海")));
    }
}
