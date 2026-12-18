package com.agentticket.common.security;

import java.util.Set;

/**
 * 已认证的当前用户。
 *
 * <p>关键约束：这个对象只能由 {@code CurrentUserInterceptor} 从
 * <b>服务端请求上下文</b>构造，绝不允许从 LLM 的 tool 参数里读取 userId。
 * 否则用户可以诱导模型传别人的 id 来越权查询。
 */
public record CurrentUser(Long id, String username, Set<String> roles) {

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }

    /** IT 支持或管理员才能处理别人的工单。 */
    public boolean isSupport() {
        return hasRole("IT_SUPPORT") || hasRole("ADMIN");
    }
}