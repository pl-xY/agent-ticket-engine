package com.agentticket.common.enums;

/**
 * 单个 step 的执行状态。这是整个恢复协议的类型基础。
 *
 * <p>关键语义：
 * <ul>
 *   <li>{@link #RUNNING}：已经提交"开始执行"，Tool 可能已经产生业务副作用，
 *       但结果还没落库。恢复时必须先对账，绝不能直接重跑。</li>
 *   <li>{@link #UNKNOWN}：无法判断副作用是否发生（例如外部 Tool 不支持幂等键），
 *       必须转人工，不允许自动重试。</li>
 *   <li>{@link #FAILED}：可以区分"可重试失败"和"不可重试失败"，
 *       重试必须复用同一个 idempotency_key。</li>
 * </ul>
 */
public enum StepStatus {

    /** 已创建，尚未执行。 */
    PENDING,

    /** 已开始执行，结果未知。 */
    RUNNING,

    /** 执行成功，observation 已落库。 */
    SUCCEEDED,

    /** 执行失败，错误已落库。 */
    FAILED,

    /** 结果无法确认，需要人工/对账。 */
    UNKNOWN,

    /** 被跳过（例如条件不满足、已由其他分支完成）。 */
    SKIPPED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == SKIPPED;
    }

    /** 是否可以直接复用历史结果，无需再次执行。 */
    public boolean canReuseResult() {
        return this == SUCCEEDED || this == SKIPPED;
    }

    /** 是否需要在恢复时先做副作用对账。 */
    public boolean needsReconcile() {
        return this == RUNNING || this == UNKNOWN;
    }

    /** 是否允许以同一幂等键安全重试。 */
    public boolean canRetrySafely() {
        return this == PENDING || this == FAILED;
    }
}