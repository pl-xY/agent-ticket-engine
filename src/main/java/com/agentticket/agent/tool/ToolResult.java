package com.agentticket.agent.tool;

/** Tool 执行结果。data 会被序列化后作为 observation 落库。 */
public record ToolResult(boolean success, Object data, String message) {

    public static ToolResult ok(Object data) {
        return new ToolResult(true, data, null);
    }

    public static ToolResult ok(Object data, String message) {
        return new ToolResult(true, data, message);
    }

    public static ToolResult fail(String message) {
        return new ToolResult(false, null, message);
    }
}