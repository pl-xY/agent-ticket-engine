package com.agentticket.common.enums;

/**
 * 一次 Agent Run 的生命周期状态。
 *
 * <pre>
 * PENDING ──START──▶ RUNNING ──SUCCEED──▶ SUCCEEDED
 *    │                 │  ▲  │
 *    │                 │  │  ├──FAIL────▶ FAILED
 *    │                 │  │  ├──CANCEL──▶ CANCELLED
 *    │                 │  │  └──WAIT_APPROVAL──▶ WAITING_APPROVAL
 *    │                 │  └────APPROVE──────────────┘
 *    └──CANCEL──▶ CANCELLED
 * </pre>
 *
 * 恢复扫描只处理 {@link #RUNNING}：这类 run 可能停在某个 Tool 调用中间，
 * 必须通过幂等键对账，而不是简单重跑。
 */
public enum RunStatus {

    /** 已创建，尚未开始执行。 */
    PENDING,

    /** 执行中，可能停在任意 step。 */
    RUNNING,

    /** 等待人工审批（高风险操作）。 */
    WAITING_APPROVAL,

    /** 成功终态。 */
    SUCCEEDED,

    /** 失败终态。 */
    FAILED,

    /** 取消终态。 */
    CANCELLED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }

    /** 是否需要启动恢复扫描。 */
    public boolean needsRecovery() {
        return this == RUNNING;
    }
}