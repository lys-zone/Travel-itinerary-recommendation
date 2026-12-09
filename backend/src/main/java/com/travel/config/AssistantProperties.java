package com.travel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 智能助手配置（第四版）。
 * <p>
 * 地址、密钥、模型任一为空时只走规则解析，接口仍可用。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.assistant")
public class AssistantProperties {

    /** 关闭后只走规则解析 */
    private boolean enabled = true;

    private String llmBaseUrl = "";

    private String llmApiKey = "";

    private String llmModel = "";

    /** 单次意图解析超时（毫秒），超时即回落规则 */
    private long llmTimeoutMs = 6000;

    /** 自然语言回答超时（毫秒），比意图解析放宽 */
    private long llmChatTimeoutMs = 20000;

    private int llmMaxTokens = 1024;

    /** 关闭思考链，避免推理内容占满 max_tokens 导致 content 为空、耗时变长 */
    private boolean llmDisableThinking = true;

    /** 是否具备调用大模型的条件 */
    public boolean llmConfigured() {
        return enabled
                && llmBaseUrl != null && !llmBaseUrl.isBlank()
                && llmApiKey != null && !llmApiKey.isBlank()
                && llmModel != null && !llmModel.isBlank();
    }
}
