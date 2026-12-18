package com.agentticket.domain.agent;

import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;

import java.time.Instant;
import java.util.Map;

/**
 * Agent 执行步骤读模型。
 *
 * <p>只保存可审计的决策摘要，不保存完整隐式推理文本。
 * actionArgs / observation 是 JSONB。
 */
public record AgentStep(
        Long id,
        long runId,
        int stepNo,
        Long parentStepId,
        StepType stepType,
        String decisionSummary,
        String intent,
        String actionName,
        Map<String, Object> actionArgs,
        Map<String, Object> observation,
        StepStatus status,
        String idempotencyKey,
        int attempt,
        Integer promptTokens,
        Integer completionTokens,
        Integer latencyMs,
        String errorMessage,
        Instant startedAt,
        Instant finishedAt
) {
}