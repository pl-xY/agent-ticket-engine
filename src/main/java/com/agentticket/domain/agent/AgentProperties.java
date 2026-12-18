package com.agentticket.domain.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Agent 执行约束。所有值都有默认值，配置缺失时不会导致 0 步/0 token 的异常行为。
 */
@ConfigurationProperties(prefix = "app.agent")
public record AgentProperties(
        int maxSteps,
        int maxToolCallsPerDecision,
        int tokenBudget,
        int runTimeoutSeconds,
        int toolTimeoutSeconds,
        int maxActiveRunsPerUser
) {

    public AgentProperties {
        if (maxSteps <= 0) {
            maxSteps = 8;
        }
        if (maxToolCallsPerDecision <= 0) {
            maxToolCallsPerDecision = 3;
        }
        if (tokenBudget <= 0) {
            tokenBudget = 20_000;
        }
        if (runTimeoutSeconds <= 0) {
            runTimeoutSeconds = 120;
        }
        if (toolTimeoutSeconds <= 0) {
            toolTimeoutSeconds = 30;
        }
        if (maxActiveRunsPerUser <= 0) {
            maxActiveRunsPerUser = 1;
        }
    }
}