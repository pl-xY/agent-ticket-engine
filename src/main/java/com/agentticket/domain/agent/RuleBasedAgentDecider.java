package com.agentticket.domain.agent;

import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;

import java.util.List;
import java.util.Map;

/**
 * 无模型 key 时的规则决策器。
 *
 * <p>它不是"玩具"：它的存在让整个执行引擎、状态持久化、幂等和 RAG 能在没有
 * 外部依赖的情况下被测试和演示。生产环境由 {@code LlmAgentDecider} 替换，
 * 但执行引擎完全不变。
 */
public class RuleBasedAgentDecider implements AgentDecider {

    @Override
    public AgentDecision decide(String userMessage, List<AgentStep> history) {
        // 已经有工具执行成功，直接收尾，避免无限循环
        boolean toolDone = history.stream()
                .anyMatch(s -> s.stepType() == StepType.TOOL && s.status() == StepStatus.SUCCEEDED);
        if (toolDone) {
            return AgentDecision.finish(summarizeLastObservation(history));
        }

        String msg = userMessage == null ? "" : userMessage;

        // 场景一：故障排查，优先查知识库（只读，无副作用）
        if (containsAny(msg, "怎么办", "怎么解决", "如何排查", "排查", "连不上", "连接不上",
                "无法连接", "打不开", "不能访问", "访问不了")) {
            return AgentDecision.callTool(
                    "KNOWLEDGE_SEARCH", "knowledgeSearch",
                    Map.of("query", msg, "topK", 3),
                    "用户描述故障，先检索知识库");
        }

        // 场景二：查询自己的工单
        if (containsAny(msg, "我的工单", "查询工单", "查工单", "工单列表", "我的报修")) {
            return AgentDecision.callTool(
                    "QUERY_TICKETS", "getMyTickets", Map.of(),
                    "用户想查询自己的工单");
        }

        // 场景三：创建工单
        if (containsAny(msg, "提工单", "建单", "创建工单", "报修", "提交工单", "故障")) {
            String title = msg.length() > 40 ? msg.substring(0, 40) : msg;
            return AgentDecision.callTool(
                    "CREATE_TICKET", "createTicket",
                    Map.of(
                            "title", title,
                            "description", msg,
                            "category", "OTHER",
                            "priority", 3
                    ),
                    "用户明确要求创建工单");
        }

        return AgentDecision.finish("我可以帮你排查故障、查询自己的工单，或创建工单。请补充具体问题。");
    }

    private boolean containsAny(String text, String... keywords) {
        for (String k : keywords) {
            if (text.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private String summarizeLastObservation(List<AgentStep> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            AgentStep step = history.get(i);
            if (step.stepType() == StepType.TOOL && step.observation() != null) {
                return "已完成：" + step.observation();
            }
        }
        return "已完成。";
    }
}