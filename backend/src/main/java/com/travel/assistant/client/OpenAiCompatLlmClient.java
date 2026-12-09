package com.travel.assistant.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.config.AssistantProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class OpenAiCompatLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatLlmClient.class);
    private static final String JSON_SYSTEM = "你是旅行意图解析器，只输出合法 JSON，不输出 Markdown。";

    private final AssistantProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatLlmClient(AssistantProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(properties.getLlmTimeoutMs(), 5000)))
                .build();
    }

    @Override
    public String complete(String prompt) {
        return request(JSON_SYSTEM, prompt, true, properties.getLlmTimeoutMs());
    }

    @Override
    public String chat(String systemPrompt, String userPrompt) {
        return request(systemPrompt, userPrompt, false, properties.getLlmChatTimeoutMs());
    }

    private String request(String systemPrompt, String userPrompt, boolean jsonMode, long timeoutMs) {
        try {
            String endpoint = properties.getLlmBaseUrl().replaceAll("/+$", "");
            if (!endpoint.endsWith("/chat/completions")) endpoint += "/chat/completions";

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", properties.getLlmModel());
            body.put("temperature", jsonMode ? 0.1 : 0.7);
            body.put("max_tokens", properties.getLlmMaxTokens());
            if (jsonMode) body.put("response_format", Map.of("type", "json_object"));
            if (properties.isLlmDisableThinking()) body.put("enable_thinking", false);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)));

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + properties.getLlmApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body),
                            java.nio.charset.StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("智能助手模型调用失败，HTTP {}", response.statusCode());
                throw new IllegalStateException("模型返回 HTTP " + response.statusCode());
            }
            JsonNode content = objectMapper.readTree(response.body())
                    .path("choices").path(0).path("message").path("content");
            if (!content.isTextual() || content.asText().isBlank()) {
                throw new IllegalStateException("模型返回内容为空");
            }
            return content.asText();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模型调用被中断", e);
        } catch (Exception e) {
            // 不打印请求体、提示词和响应，避免泄露用户输入与配置
            log.warn("智能助手模型调用异常：{}", e.getClass().getSimpleName());
            throw new IllegalStateException("模型调用失败", e);
        }
    }
}
