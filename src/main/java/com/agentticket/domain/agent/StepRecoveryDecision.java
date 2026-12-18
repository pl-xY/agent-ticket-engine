package com.agentticket.domain.agent;

import com.agentticket.common.enums.StepStatus;

/**
 * 恢复决策：给定一个 step 的当前状态，决定恢复时该做什么。
 *
 * <p>这是断点恢复的"策略层"，真正的执行逻辑在 {@code AgentRecoveryService}。
 * 把决策与执行分离的好处是：策略可以单测，而且面试时能一句话讲清
 * "每种状态为什么这么处理"。
 *
 * <pre>
 * SUCCEEDED  → REUSE_RESULT        结果已落库，直接复用
 * SKIPPED    → SKIP                已确定无需执行
 * PENDING    → RETRY_SAFE          尚未开始，可安全重试
 * FAILED     → RETRY_SAFE          失败可重试（复用同一幂等键）
 * RUNNING    → RECONCILE           可能已产生副作用，先用幂等键反查业务表
 * UNKNOWN    → MANUAL_INTERVENTION 无法确认副作用，禁止自动重试，转人工
 * </pre>
 */
public enum StepRecoveryDecision {

    /** 复用已落库的结果。 */
    REUSE_RESULT,

    /** 以同一幂等键安全重试。 */
    RETRY_SAFE,

    /** 先对账：用幂等键反查业务表，确认副作用是否已经发生。 */
    RECONCILE,

    /** 转人工处理，不允许自动重试。 */
    MANUAL_INTERVENTION,

    /** 跳过。 */
    SKIP;

    public static StepRecoveryDecision decide(StepStatus status) {
        if (status == null) {
            return MANUAL_INTERVENTION;
        }
        return switch (status) {
            case SUCCEEDED -> REUSE_RESULT;
            case SKIPPED -> SKIP;
            case PENDING, FAILED -> RETRY_SAFE;
            case RUNNING -> RECONCILE;
            case UNKNOWN -> MANUAL_INTERVENTION;
        };
    }

    /** 是否允许自动继续，无需人工介入。 */
    public boolean canProceedAutomatically() {
        return this != MANUAL_INTERVENTION;
    }
}