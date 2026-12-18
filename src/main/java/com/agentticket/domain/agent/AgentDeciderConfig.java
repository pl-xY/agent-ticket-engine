package com.agentticket.domain.agent;

import com.agentticket.agent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 决策器装配。
 *
 * <p>这里刻意不用 @ConditionalOnBean / @ConditionalOnMissingBean 的组合，
 * 因为同一配置类里的 bean 条件评估顺序容易踩坑。直接在 @Bean 方法里判断：
 * 有 key 就用模型，没有就回退规则决策器。逻辑显式、可预测。
 */
@Configuration
@EnableConfigurationProperties({AgentProperties.class, LlmProperties.class})
public class AgentDeciderConfig {

    @Bean
    public AgentDecider agentDecider(LlmProperties llmProperties,
                                     ToolRegistry toolRegistry,
                                     ObjectMapper objectMapper) {
        if (!llmProperties.hasApiKey()) {
            return new RuleBasedAgentDecider();
        }

        ChatModel chatModel = OpenAiChatModel.builder()
                .baseUrl(llmProperties.baseUrl())
                .apiKey(llmProperties.apiKey())
                .modelName(llmProperties.modelName())
                .temperature(llmProperties.temperature())
                .timeout(Duration.ofSeconds(llmProperties.timeoutSeconds()))
                .maxRetries(1)
                .logRequests(llmProperties.logRequests())
                .logResponses(llmProperties.logResponses())
                .build();

        return new LlmAgentDecider(chatModel, toolRegistry, objectMapper);
    }
}