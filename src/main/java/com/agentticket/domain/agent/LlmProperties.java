package com.agentticket.domain.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型接入配置。任何 OpenAI 兼容端点都可以。
 */
@ConfigurationProperties(prefix = "app.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String modelName,
        double temperature,
        int timeoutSeconds,
        boolean logRequests,
        boolean logResponses
) {

    public LlmProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        }
        if (modelName == null || modelName.isBlank()) {
            modelName = "qwen-plus";
        }
        if (temperature < 0 || temperature > 2) {
            temperature = 0.2;
        }
        if (timeoutSeconds <= 0) {
            timeoutSeconds = 60;
        }
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}