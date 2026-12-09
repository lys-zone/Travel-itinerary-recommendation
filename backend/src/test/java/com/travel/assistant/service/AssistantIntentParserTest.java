package com.travel.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.assistant.client.LlmClient;
import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.config.AssistantProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssistantIntentParserTest {

    private final RuleIntentParser rule = new RuleIntentParser(new CityScopeGuard());
    private final ObjectMapper objectMapper = new ObjectMapper();

    private AssistantIntentParser parser(LlmClient client, boolean configured) {
        AssistantProperties properties = new AssistantProperties();
        properties.setLlmBaseUrl(configured ? "https://example.com/v1" : "");
        properties.setLlmApiKey(configured ? "test" : "");
        properties.setLlmModel(configured ? "test" : "");
        return new AssistantIntentParser(rule, new LlmIntentParser(client, objectMapper), properties);
    }

    private IntentResult parse(AssistantIntentParser parser, String text) {
        IntentParseRequest request = new IntentParseRequest();
        request.setText(text);
        return parser.parse(request);
    }

    @Test
    void usesRuleWhenLlmNotConfigured() {
        IntentResult result = parse(parser(failing(new IllegalStateException("未配置模型时不应调用")), false),
                "杭州两天一晚，预算800，别太赶");
        assertEquals("rule", result.getSource());
        assertEquals(2, result.getSlots().getDays());
    }

    @Test
    void fallsBackWhenLlmFails() {
        IntentResult result = parse(parser(failing(new IllegalStateException("timeout")), true),
                "带孩子去杭州玩三天，住便宜点");
        assertEquals("rule", result.getSource());
        assertEquals("family", result.getSlots().getCompanion());
        assertEquals("cheap", result.getSlots().getLodgingPreference());
    }

    @Test
    void normalizesModelEnumsAndKeepsRuleFacts() {
        String json = """
                {"slots":{"days":3,"companion":"child","pace":"relaxed",
                "interests":["风景名胜","不存在的类别"],"budgetAmount":800,
                "preferredTags":["自然风光"]}}
                """;
        IntentResult result = parse(parser(returning(json), true), "带孩子去杭州玩三天，预算800，住便宜点");
        assertEquals("llm", result.getSource());
        assertEquals("family", result.getSlots().getCompanion());
        assertEquals("relaxed", result.getSlots().getPace());
        assertEquals("cheap", result.getSlots().getLodgingPreference());
        assertEquals(800, result.getSlots().getBudgetAmount().intValue());
        assertEquals(1, result.getSlots().getInterests().size());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("不支持")));
    }

    @Test
    void cheapLodgingDoesNotBecomeLowBudget() {
        String json = "{\"slots\":{\"days\":3,\"companion\":\"family\",\"pace\":\"relaxed\",\"budgetLevel\":\"low\",\"interests\":[\"风景名胜\"]}}";
        IntentResult result = parse(parser(returning(json), true), "带孩子去杭州玩三天，住便宜点");
        assertEquals(null, result.getSlots().getBudgetLevel());
        // 预算不再是必问项：省钱住宿不应被当成整体预算缺失
        assertFalse(result.getMissing().contains("budget"));
        assertTrue(result.getMissing().stream().noneMatch("days"::equals));
    }

    @Test
    void cityWarningStillAppliesWhenLlmResponds() {
        IntentResult result = parse(parser(returning("{\"slots\":{\"days\":3}}"), true),
                "去上海玩三天，想看自然风光");
        assertEquals("llm", result.getSource());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("上海")));
    }

    private LlmClient failing(RuntimeException error) {
        return new LlmClient() {
            @Override
            public String complete(String prompt) {
                throw error;
            }

            @Override
            public String chat(String systemPrompt, String userPrompt) {
                throw error;
            }
        };
    }

    private LlmClient returning(String value) {
        return new LlmClient() {
            @Override
            public String complete(String prompt) {
                return value;
            }

            @Override
            public String chat(String systemPrompt, String userPrompt) {
                return value;
            }
        };
    }
}
