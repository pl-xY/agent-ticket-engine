package com.agentticket.domain.agent;

import java.util.List;

/**
 * 决策器：根据用户消息和执行历史，决定下一步做什么。
 *
 * <p>两个实现：
 * <ul>
 *   <li>{@code LlmAgentDecider}：有 API key 时用模型决策；</li>
 *   <li>{@code RuleBasedAgentDecider}：无 key 时用规则决策，保证本地可跑通全流程。</li>
 * </ul>
 *
 * <p>执行引擎不关心是哪一个实现，这也是"Agent 运行时"和"模型"解耦的地方。
 */
public interface AgentDecider {

    AgentDecision decide(String userMessage, List<AgentStep> history);
}