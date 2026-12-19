package com.agentticket.domain.agent;

import java.util.Map;

/**
 * 一次模型决策的结果。
 *
 * <p>这是"结构化决策"的载体：执行引擎只认这个对象，不解析模型自由文本。
 * 解析失败时由 Decider 返回 {@link #error(String)}，保证循环一定停得下来。
 *
 * @param intent         意图标签，用于审计和统计
 * @param tool           要调用的工具名；done=true 时为 null
 * @param args           工具参数
 * @param done           是否结束
 * @param answer         结束时的最终回答
 * @param summary        简短决策摘要（落库用，不存完整推理）
 * @param inputTokens    本次决策消耗的输入 token（规则决策器为 0）
 * @param outputTokens   本次决策消耗的输出 token（规则决策器为 0）
 */
public record AgentDecision(
        String intent,
        String tool,
        Map<String, Object> args,
        boolean done,
        String answer,
        String summary,
        int inputTokens,
        int outputTokens
) {

    public static AgentDecision callTool(String intent, String tool,
                                         Map<String, Object> args, String summary) {
        return new AgentDecision(intent, tool, args, false, null, summary, 0, 0);
    }

    public static AgentDecision error(String message) {
        return new AgentDecision("ERROR", null, Map.of(), true, message, "decision failed", 0, 0);
    }

    public static AgentDecision finish(String answer) {
        return new AgentDecision("FINISH", null, Map.of(), true, answer, "task finished", 0, 0);
    }

    /** 附带模型 token 用量，供执行引擎做预算控制与落库。 */
    public AgentDecision withUsage(int inputTokens, int outputTokens) {
        return new AgentDecision(intent, tool, args, done, answer, summary, inputTokens, outputTokens);
    }

    public int totalTokens() {
        return inputTokens + outputTokens;
    }
}
