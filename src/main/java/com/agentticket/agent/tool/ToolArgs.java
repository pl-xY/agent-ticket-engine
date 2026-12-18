package com.agentticket.agent.tool;

import com.agentticket.common.enums.TicketStatus;

import java.util.Map;

/** Tool 参数的容错读取。模型给的参数类型经常不稳定，统一在这里收口。 */
public final class ToolArgs {

    private ToolArgs() {
    }

    public static String string(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    public static String string(Map<String, Object> args, String key, String defaultValue) {
        String v = string(args, key);
        return (v == null || v.isBlank()) ? defaultValue : v;
    }

    public static int integer(Map<String, Object> args, String key, int defaultValue) {
        Object v = args == null ? null : args.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    public static Short shortValue(Map<String, Object> args, String key, Short defaultValue) {
        int v = integer(args, key, defaultValue == null ? 3 : defaultValue);
        if (v < 1) {
            v = 1;
        }
        if (v > 5) {
            v = 5;
        }
        return (short) v;
    }

    /** 解析工单状态，非法值返回 null（表示不过滤）。 */
    public static TicketStatus ticketStatus(Map<String, Object> args, String key) {
        String raw = string(args, key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return TicketStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}