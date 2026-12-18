package com.agentticket.common.enums;

/**
 * 工单业务状态（与 Agent 执行状态完全解耦）。
 *
 * <pre>
 * PENDING ──ASSIGN──▶ PROCESSING ──RESOLVE──▶ RESOLVED ──CLOSE──▶ CLOSED
 *    │                   │  ▲                    │                  │
 *    │                RETURN │                    └────REOPEN───────┘
 *    └──CANCEL──▶ CLOSED   └───────────────────────────────────────┘
 * </pre>
 *
 * 约束：状态只能通过 {@code TicketStateMachine} 转移，任何 Service 都不允许
 * 直接 setStatus。
 */
public enum TicketStatus {

    /** 待处理：已创建，尚未分配。 */
    PENDING,

    /** 处理中：已分配给支持人员。 */
    PROCESSING,

    /** 已解决：业务上已处理完，等待关闭。 */
    RESOLVED,

    /** 已关闭：终态，可重开。 */
    CLOSED;

    public boolean isTerminal() {
        return this == CLOSED;
    }

    /** 是否允许被 Agent/用户继续推进（用于 Tool 前置校验）。 */
    public boolean isActive() {
        return this == PENDING || this == PROCESSING;
    }
}