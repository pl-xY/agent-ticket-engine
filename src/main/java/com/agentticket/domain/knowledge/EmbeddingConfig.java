package com.agentticket.domain.knowledge;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 向量化装配。
 *
 * <p>和 AgentDeciderConfig 一样的策略：有 key 用真实模型，没有 key 用本地降级，
 * 让整条 RAG 链路在离线环境下也能跑通和测试。
 */
@Configuration
@EnableConfigurationProperties(EmbeddingProperties.class)
public class EmbeddingConfig {

    @Bean
    public EmbeddingProvider embeddingProvider(EmbeddingProperties properties) {
        if (!properties.hasApiKey()) {
            return new HashEmbeddingProvider(properties.dimensions());
        }

        EmbeddingModel model = OpenAiEmbeddingModel.builder()
                .baseUrl(properties.baseUrl())
                .apiKey(properties.apiKey())
                .modelName(properties.modelName())
                .dimensions(properties.dimensions())
                .timeout(Duration.ofSeconds(properties.timeoutSeconds()))
                .maxRetries(1)
                .build();

        return new OpenAiEmbeddingProvider(model, properties.dimensions());
    }
}