package com.agentticket.domain.agent;

import com.agentticket.common.enums.RunStatus;

import java.time.Instant;

/**
 * 一次 Agent run 的读模型。
 *
 * @param deadline    本次 run 的硬截止时间（创建时按 runTimeoutSeconds 计算）
 * @param requestKey  请求级幂等键（来自 Idempotency-Key 请求头，可为空）
 * @param finalAnswer 成功收尾时的最终回答，用于请求级幂等重放
 */
public record AgentRun(
        Long id,
        String runNo,
        long userId,
        String sessionId,
        String userMessage,
        RunStatus status,
        String intent,
        int currentStep,
        int totalTokens,
        int tokenBudget,
        Instant deadline,
        String requestKey,
        String finalAnswer,
        int version,
        String errorMessage,
        Instant createdAt,
        Instant finishedAt
) {
}
