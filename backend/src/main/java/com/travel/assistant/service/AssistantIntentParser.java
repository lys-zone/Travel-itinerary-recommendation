package com.travel.assistant.service;

import com.travel.assistant.dto.IntentParseRequest;
import com.travel.assistant.dto.IntentResult;
import com.travel.config.AssistantProperties;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/** 双通道编排：规则保证可用，模型成功时补全槽位 */
@Component
@Primary
public class AssistantIntentParser implements IntentParser {

    private final RuleIntentParser ruleIntentParser;
    private final LlmIntentParser llmIntentParser;
    private final AssistantProperties properties;

    public AssistantIntentParser(RuleIntentParser ruleIntentParser, LlmIntentParser llmIntentParser,
                                 AssistantProperties properties) {
        this.ruleIntentParser = ruleIntentParser;
        this.llmIntentParser = llmIntentParser;
        this.properties = properties;
    }

    @Override
    public IntentResult parse(IntentParseRequest request) {
        IntentResult result = ruleIntentParser.parse(request);
        if (properties.llmConfigured()) {
            llmIntentParser.enhance(request, result);
            ruleIntentParser.refresh(result);
        }
        return result;
    }
}
