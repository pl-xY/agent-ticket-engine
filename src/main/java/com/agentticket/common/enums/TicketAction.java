package com.agentticket.common.enums;

/**
 * 工单状态变更动作。每个动作对应一条允许的状态边，见 {@code TicketStateMachine}。
 */
public enum TicketAction {

    /** 创建工单：无前置状态。 */
    CREATE,

    /** 分配处理人：PENDING -> PROCESSING。 */
    ASSIGN,

    /** 标记已解决：PROCESSING -> RESOLVED。 */
    RESOLVE,

    /** 退回：PROCESSING -> PENDING。 */
    RETURN,

    /** 关闭：RESOLVED -> CLOSED。 */
    CLOSE,

    /** 重开：CLOSED/RESOLVED -> PROCESSING。 */
    REOPEN,

    /** 取消：PENDING/PROCESSING -> CLOSED。 */
    CANCEL
}