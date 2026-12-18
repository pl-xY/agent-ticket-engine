package com.agentticket.domain.knowledge;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 向量化配置。
 *
 * <p>注意 {@code dimensions} 必须与 V1 schema 里的 {@code vector(1024)} 一致，
 * 否则 KnowledgeService 启动时会直接失败，而不是等到第一次入库才报错。
 */
@ConfigurationProperties(prefix = "app.embedding")
public record EmbeddingProperties(
        String baseUrl,
        String apiKey,
        String modelName,
        int dimensions,
        int timeoutSeconds
) {

    public EmbeddingProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        }
        if (modelName == null || modelName.isBlank()) {
            modelName = "text-embedding-v3";
        }
        if (dimensions <= 0) {
            dimensions = 1024;
        }
        if (timeoutSeconds <= 0) {
            timeoutSeconds = 30;
        }
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}