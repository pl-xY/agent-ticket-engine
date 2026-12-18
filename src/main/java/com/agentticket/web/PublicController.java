package com.agentticket.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 公开接口：只用于演示页面初始化。
 *
 * <p>路径在 {@code /api/public/**} 下，被身份拦截器排除。
 * 只暴露 id / username / roles，不暴露密码等敏感字段。
 */
@RestController
@RequestMapping("/api/public")
public class PublicController {

    private final JdbcTemplate jdbc;

    public PublicController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users() {
        return jdbc.queryForList(
                """
                SELECT u.id,
                       u.username,
                       u.display_name AS "displayName",
                       string_agg(r.code, ',') AS roles
                FROM sys_user u
                LEFT JOIN user_role ur ON ur.user_id = u.id
                LEFT JOIN sys_role r ON r.id = ur.role_id
                WHERE u.status = 1
                GROUP BY u.id, u.username, u.display_name
                ORDER BY u.id
                """);
    }
}