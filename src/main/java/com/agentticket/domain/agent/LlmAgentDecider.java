package com.agentticket.domain.agent;

import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.common.enums.StepType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于模型的决策器：使用 LangChain4j 的原生 function calling。
 *
 * <p>它只负责"让模型输出一个结构化决策"，不负责执行、不负责持久化。
 * 工具定义通过 {@link ChatRequest#toolSpecifications()} 传给模型，
 * 模型返回 {@link AiMessage#toolExecutionRequests()} 或自然语言回答；
 * 同时读取 {@link ChatResponse#tokenUsage()} 回传给执行引擎做预算控制。
 *
 * <p>历史步骤会被重建成标准的 assistant(tool_calls) / tool 消息序列，
 * 这样多步循环时模型看到的是真实对话轨迹，而不是拼接文本。
 *
 * <p>任何模型异常、空响应、未知工具都会返回 ERROR，保证 Agent 循环一定停得下来。
 */
public class LlmAgentDecider implements AgentDecider {

    private static final Logger log = LoggerFactory.getLogger(LlmAgentDecider.class);

    private static final String SYSTEM_PROMPT = """
            你是一个 IT 工单 Agent，通过调用工具帮助用户处理 IT 故障与工单诉求。

            规则：
            1. 只能通过提供的工具完成业务操作，不要编造工单号、查询结果或知识库内容；
            2. 用户明确要求建单、报修，或描述了故障且需要登记时，调用 createTicket；
            3. 用户描述故障、询问怎么办/如何排查时，优先调用 knowledgeSearch 检索指引；
            4. 用户想查看自己的工单时，调用 getMyTickets；
            5. 信息不足时不要调用工具，直接用自然语言向用户追问；
            6. 用户请求已完成或无需工具时，直接用自然语言给出最终回答；
            7. 工具返回失败时，向用户说明原因，不要重复调用同一个失败的工具；
            8. 回答使用简体中文，简洁准确。
            """;

    /** 工具名 → 审计用意图标签，保持与评测用例的 expectedIntent 一致。 */
    private static final Map<String, String> TOOL_INTENTS = Map.of(
            "createTicket", "CREATE_TICKET",
            "getMyTickets", "QUERY_TICKETS",
            "knowledgeSearch", "KNOWLEDGE_SEARCH"
    );

    private final ChatModel chatModel;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final List<ToolSpecification> toolSpecifications;

    public LlmAgentDecider(ChatModel chatModel, ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.chatModel = chatModel;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
        this.toolSpecifications = buildToolSpecifications();
    }

    @Override
    public AgentDecision decide(String userMessage, List<AgentStep> history) {
        ChatRequest request = ChatRequest.builder()
                .messages(buildMessages(userMessage, history))
                .toolSpecifications(toolSpecifications)
                .build();

        ChatResponse response;
        try {
            response = chatModel.chat(request);
        } catch (Exception e) {
            log.warn("LLM call failed: {}", e.getMessage());
            return AgentDecision.error("模型调用失败，请稍后重试。");
        }

        if (response == null) {
            return AgentDecision.error("模型没有返回内容。");
        }

        TokenUsage usage = response.tokenUsage();
        int inputTokens = usage == null || usage.inputTokenCount() == null ? 0 : usage.inputTokenCount();
        int outputTokens = usage == null || usage.outputTokenCount() == null ? 0 : usage.outputTokenCount();

        return toDecision(response.aiMessage()).withUsage(inputTokens, outputTokens);
    }

    // ------------------------------------------------------------------
    // 工具定义
    // ------------------------------------------------------------------

    private List<ToolSpecification> buildToolSpecifications() {
        List<ToolSpecification> specs = new ArrayList<>();
        for (Tool tool : toolRegistry.all()) {
            try {
                Map<String, Object> spec = new LinkedHashMap<>();
                spec.put("name", tool.name());
                spec.put("description", tool.description());
                spec.put("parameters", objectMapper.readValue(tool.parameterSchema(), Map.class));
                specs.add(ToolSpecification.fromJson(objectMapper.writeValueAsString(spec)));
            } catch (Exception e) {
                throw new IllegalStateException(
                        "Invalid tool specification for " + tool.name() + ": " + e.getMessage(), e);
            }
        }
        return List.copyOf(specs);
    }

    // ------------------------------------------------------------------
    // 历史重建：AgentStep 列表 → 标准 ChatMessage 序列
    // ------------------------------------------------------------------

    private List<ChatMessage> buildMessages(String userMessage, List<AgentStep> history) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(SYSTEM_PROMPT));
        messages.add(UserMessage.from(userMessage == null ? "" : userMessage));

        Map<Long, Integer> stepNoById = new HashMap<>();
        for (AgentStep step : history) {
            if (step.id() != null) {
                stepNoById.put(step.id(), step.stepNo());
            }
        }

        for (AgentStep step : history) {
            if (step.stepType() == StepType.DECISION && step.actionName() != null) {
                // assistant: 发起一次工具调用
                ToolExecutionRequest call = ToolExecutionRequest.builder()
                        .id(callId(step.stepNo()))
                        .name(step.actionName())
                        .arguments(toJson(step.actionArgs()))
                        .build();
                messages.add(AiMessage.from(call));
            } else if (step.stepType() == StepType.TOOL && step.parentStepId() != null) {
                // tool: 对应 DECISION 的执行结果
                Integer parentStepNo = stepNoById.get(step.parentStepId());
                if (parentStepNo == null || step.actionName() == null) {
                    continue;
                }
                messages.add(ToolExecutionResultMessage.from(
                        callId(parentStepNo), step.actionName(), toolResultText(step)));
            }
        }
        return messages;
    }

    private String callId(int stepNo) {
        return "call-" + stepNo;
    }

    private String toolResultText(AgentStep step) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", step.status().name());
        if (step.observation() != null) {
            body.put("observation", step.observation());
        }
        if (step.errorMessage() != null) {
            body.put("error", step.errorMessage());
        }
        return toJson(body);
    }

    // ------------------------------------------------------------------
    // 响应解析
    // ------------------------------------------------------------------

    private AgentDecision toDecision(AiMessage aiMessage) {
        if (aiMessage == null) {
            return AgentDecision.error("模型没有返回内容。");
        }

        List<ToolExecutionRequest> requests = aiMessage.toolExecutionRequests();
        if (requests != null && !requests.isEmpty()) {
            if (requests.size() > 1) {
                log.warn("Model returned {} tool calls, executing only the first: {}",
                        requests.size(), requests.get(0).name());
            }
            ToolExecutionRequest req = requests.get(0);
            if (req.name() == null || !toolRegistry.contains(req.name())) {
                return AgentDecision.error("抱歉，我无法为这个请求选择合适的工具。");
            }
            Map<String, Object> args = parseArgs(req.arguments());
            if (args == null) {
                return AgentDecision.error("工具参数格式错误，未执行。");
            }
            String intent = TOOL_INTENTS.getOrDefault(req.name(), "CALL_TOOL");
            return AgentDecision.callTool(intent, req.name(), args, "调用工具 " + req.name());
        }

        String text = aiMessage.text();
        if (text == null || text.isBlank()) {
            return AgentDecision.error("模型没有返回内容。");
        }
        return AgentDecision.finish(text.trim());
    }

    private Map<String, Object> parseArgs(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                    raw, new TypeReference<Map<String, Object>>() {
                    });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            log.warn("Cannot parse tool arguments");
            return null;
        }
    }

    private String toJson(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
