package com.agentticket.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 演示版身份解析：从 {@code X-User-Id} 请求头读取用户，加载后写入
 * {@link CurrentUserContext}。
 *
 * <p>生产环境替换为 JWT/SSO 解析。替换时只需改这里，
 * 业务代码和 Tool 都只依赖 {@link CurrentUser}。
 */
@Component
public class CurrentUserInterceptor implements HandlerInterceptor {

    private final UserLookup userLookup;

    public CurrentUserInterceptor(UserLookup userLookup) {
        this.userLookup = userLookup;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {

        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String raw = request.getHeader("X-User-Id");
        if (raw == null || raw.isBlank()) {
            writeUnauthorized(response, "Missing X-User-Id header");
            return false;
        }

        long userId;
        try {
            userId = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            writeUnauthorized(response, "Invalid X-User-Id");
            return false;
        }

        var user = userLookup.find(userId);
        if (user.isEmpty()) {
            writeUnauthorized(response, "Unknown or disabled user: " + userId);
            return false;
        }

        CurrentUserContext.set(user.get());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        CurrentUserContext.clear();
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}