package com.travel.assistant.client;

/** OpenAI 兼容模型客户端，供应商切换只改配置 */
public interface LlmClient {

    /** 意图解析：要求返回 JSON */
    String complete(String prompt);

    /** 自然语言对话：系统提示 + 用户内容，不强制 JSON */
    String chat(String systemPrompt, String userPrompt);
}
