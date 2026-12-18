package com.agentticket.common.exception;

/**
 * 非法的状态转移。所有状态变更都必须经过状态机，出现该异常说明调用方
 * 试图跳过状态机直接改状态，或业务上不允许该操作。
 */
public class IllegalStateTransitionException extends RuntimeException {

    private final String from;
    private final String action;

    public IllegalStateTransitionException(String from, String action, String message) {
        super(message);
        this.from = from;
        this.action = action;
    }

    public static IllegalStateTransitionException of(Object from, Object action) {
        return new IllegalStateTransitionException(
                String.valueOf(from),
                String.valueOf(action),
                "Illegal state transition: " + from + " --" + action + "--> ?"
        );
    }

    public String getFrom() {
        return from;
    }

    public String getAction() {
        return action;
    }
}