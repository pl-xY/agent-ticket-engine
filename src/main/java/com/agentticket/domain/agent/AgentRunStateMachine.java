package com.agentticket.domain.agent;

import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.exception.IllegalStateTransitionException;

import java.util.EnumMap;
import java.util.Map;

/**
 * Agent Run 生命周期状态机。
 *
 * <p>它与业务状态机（{@code TicketStateMachine}）必须分开：一个 run 可能成功但
 * 没有产生任何工单，也可能失败但已经写入了工单。两者不能互相推导。
 *
 * <p>恢复扫描只处理 {@link RunStatus#RUNNING}。扫描时必须先对 run 加乐观锁
 * （UPDATE ... WHERE status='RUNNING' AND version=?），再推进，否则两个实例
 * 会同时恢复同一个 run。
 */
public final class AgentRunStateMachine {

    /** Run 的转移动作。 */
    public enum RunAction {
        START,
        WAIT_APPROVAL,
        APPROVE,
        REJECT,
        SUCCEED,
        FAIL,
        CANCEL
    }

    private static final Map<RunStatus, Map<RunAction, RunStatus>> TRANSITIONS =
            new EnumMap<>(RunStatus.class);

    static {
        TRANSITIONS.put(RunStatus.PENDING, Map.of(
                RunAction.START, RunStatus.RUNNING,
                RunAction.CANCEL, RunStatus.CANCELLED
        ));
        TRANSITIONS.put(RunStatus.RUNNING, Map.of(
                RunAction.WAIT_APPROVAL, RunStatus.WAITING_APPROVAL,
                RunAction.SUCCEED, RunStatus.SUCCEEDED,
                RunAction.FAIL, RunStatus.FAILED,
                RunAction.CANCEL, RunStatus.CANCELLED
        ));
        TRANSITIONS.put(RunStatus.WAITING_APPROVAL, Map.of(
                RunAction.APPROVE, RunStatus.RUNNING,
                RunAction.REJECT, RunStatus.FAILED,
                RunAction.CANCEL, RunStatus.CANCELLED
        ));
    }

    private AgentRunStateMachine() {
    }

    public static RunStatus transit(RunStatus from, RunAction action) {
        if (from == null || action == null) {
            throw IllegalStateTransitionException.of(from, action);
        }
        Map<RunAction, RunStatus> edges = TRANSITIONS.get(from);
        RunStatus to = edges == null ? null : edges.get(action);
        if (to == null) {
            throw IllegalStateTransitionException.of(from, action);
        }
        return to;
    }

    public static boolean canTransit(RunStatus from, RunAction action) {
        if (from == null || action == null) {
            return false;
        }
        Map<RunAction, RunStatus> edges = TRANSITIONS.get(from);
        return edges != null && edges.containsKey(action);
    }
}