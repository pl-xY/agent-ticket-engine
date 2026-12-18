package com.agentticket.common.security;

/**
 * 请求级当前用户上下文。
 *
 * <p>注意：使用 ThreadLocal，仅适用于同步 Servlet 请求。如果后续把 Agent 执行
 * 移到线程池/虚拟线程，必须显式传递 {@link CurrentUser}，不能依赖这个上下文。
 */
public final class CurrentUserContext {

    private static final ThreadLocal<CurrentUser> HOLDER = new ThreadLocal<>();

    private CurrentUserContext() {
    }

    public static void set(CurrentUser user) {
        HOLDER.set(user);
    }

    public static CurrentUser require() {
        CurrentUser user = HOLDER.get();
        if (user == null) {
            throw new IllegalStateException("No current user in context");
        }
        return user;
    }

    public static CurrentUser getOrNull() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}