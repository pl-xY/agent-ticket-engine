package com.agentticket.common.security;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;

/**
 * 用户加载：把 sys_user + user_role 组装成 {@link CurrentUser}。
 *
 * <p>同时被两处使用：
 * <ul>
 *   <li>HTTP 拦截器：从 header 解析 userId 后加载；</li>
 *   <li>恢复服务：定时任务没有请求上下文，只能按 run.user_id 重新加载。</li>
 * </ul>
 * 统一在这里实现，避免两处逻辑漂移。
 */
@Component
public class UserLookup {

    private final JdbcTemplate jdbc;

    public UserLookup(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<CurrentUser> find(long userId) {
        String username;
        try {
            username = jdbc.queryForObject(
                    "SELECT username FROM sys_user WHERE id = ? AND status = 1",
                    String.class, userId);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }

        List<String> roles = jdbc.queryForList(
                "SELECT r.code FROM sys_role r "
                        + "JOIN user_role ur ON ur.role_id = r.id "
                        + "WHERE ur.user_id = ?",
                String.class, userId);

        return Optional.of(new CurrentUser(userId, username, new HashSet<>(roles)));
    }

    public CurrentUser require(long userId) {
        return find(userId).orElseThrow(() ->
                new IllegalStateException("User not found or disabled: " + userId));
    }
}