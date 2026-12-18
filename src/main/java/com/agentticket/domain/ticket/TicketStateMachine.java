package com.agentticket.domain.ticket;

import com.agentticket.common.enums.TicketAction;
import com.agentticket.common.enums.TicketStatus;
import com.agentticket.common.exception.IllegalStateTransitionException;

import java.util.EnumMap;
import java.util.Map;

/**
 * 工单状态机：唯一允许修改工单状态的地方。
 *
 * <p>设计要点：
 * <ul>
 *   <li>转移表是静态不可变的，不依赖 Spring 容器，便于单测；</li>
 *   <li>任何 Service / Tool 都必须调用 {@link #transit} 获取目标状态，
 *       然后再用带 version 的条件 UPDATE 落库，避免两个并发请求同时推进状态；</li>
 *   <li>非法转移直接抛异常，不做"静默忽略"，防止 Agent 把业务数据带偏。</li>
 * </ul>
 */
public final class TicketStateMachine {

    private static final Map<TicketStatus, Map<TicketAction, TicketStatus>> TRANSITIONS =
            new EnumMap<>(TicketStatus.class);

    static {
        TRANSITIONS.put(TicketStatus.PENDING, Map.of(
                TicketAction.ASSIGN, TicketStatus.PROCESSING,
                TicketAction.CANCEL, TicketStatus.CLOSED
        ));
        TRANSITIONS.put(TicketStatus.PROCESSING, Map.of(
                TicketAction.RESOLVE, TicketStatus.RESOLVED,
                TicketAction.RETURN, TicketStatus.PENDING,
                TicketAction.CANCEL, TicketStatus.CLOSED
        ));
        TRANSITIONS.put(TicketStatus.RESOLVED, Map.of(
                TicketAction.CLOSE, TicketStatus.CLOSED,
                TicketAction.REOPEN, TicketStatus.PROCESSING
        ));
        TRANSITIONS.put(TicketStatus.CLOSED, Map.of(
                TicketAction.REOPEN, TicketStatus.PROCESSING
        ));
    }

    private TicketStateMachine() {
    }

    /**
     * 计算下一状态。非法转移抛 {@link IllegalStateTransitionException}。
     */
    public static TicketStatus transit(TicketStatus from, TicketAction action) {
        if (from == null || action == null) {
            throw IllegalStateTransitionException.of(from, action);
        }
        Map<TicketAction, TicketStatus> edges = TRANSITIONS.get(from);
        TicketStatus to = edges == null ? null : edges.get(action);
        if (to == null) {
            throw IllegalStateTransitionException.of(from, action);
        }
        return to;
    }

    public static boolean canTransit(TicketStatus from, TicketAction action) {
        if (from == null || action == null) {
            return false;
        }
        Map<TicketAction, TicketStatus> edges = TRANSITIONS.get(from);
        return edges != null && edges.containsKey(action);
    }

    /**
     * 判断 Agent 是否可以对该工单执行写操作。用于 Tool 的前置校验，
     * 避免 Agent 对已关闭的工单反复操作。
     */
    public static void assertActionable(TicketStatus status) {
        if (status == null || status.isTerminal()) {
            throw new IllegalStateTransitionException(
                    String.valueOf(status), "WRITE",
                    "Ticket is not actionable in status " + status
            );
        }
    }
}