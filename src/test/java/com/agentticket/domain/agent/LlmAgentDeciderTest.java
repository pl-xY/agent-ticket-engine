package com.agentticket.domain.agent;

import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolContext;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.agent.tool.ToolResult;
import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LlmAgentDecider 的原生 function calling 解析测试。
 *
 * <p>用 stub ChatModel 替代真实模型：不依赖 API key，也能验证
 * 工具定义下发、toolExecutionRequests 解析、历史消息重建与 token 统计。
 */
class LlmAgentDeciderTest {

    private StubChatModel chatModel;
    private LlmAgentDecider decider;

    @BeforeEach
    void setUp() {
        chatModel = new StubChatModel();
        ToolRegistry registry = new ToolRegistry(List.of(
                new StubTool("createTicket",
                        "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"}},\"required\":[\"title\"]}"),
                new StubTool("getMyTickets",
                        "{\"type\":\"object\",\"properties\":{},\"required\":[]}"),
                new StubTool("knowledgeSearch",
                        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"]}")
        ));
        decider = new LlmAgentDecider(chatModel, registry, new ObjectMapper());
    }

    @Test
    void toolExecutionRequestIsParsedIntoCallToolDecision() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                        .id("call-1")
                        .name("createTicket")
                        .arguments("{\"title\":\"网络故障\",\"description\":\"连不上内网\",\"category\":\"NETWORK\",\"priority\":2}")
                        .build()))
                .tokenUsage(new TokenUsage(120, 30))
                .build();

        AgentDecision decision = decider.decide("帮我提交一张网络故障工单", List.of());

        assertThat(decision.done()).isFalse();
        assertThat(decision.tool()).isEqualTo("createTicket");
        assertThat(decision.intent()).isEqualTo("CREATE_TICKET");
        assertThat(decision.args())
                .containsEntry("title", "网络故障")
                .containsEntry("category", "NETWORK")
                .containsEntry("priority", 2);
        assertThat(decision.inputTokens()).isEqualTo(120);
        assertThat(decision.outputTokens()).isEqualTo(30);
        assertThat(decision.totalTokens()).isEqualTo(150);
    }

    @Test
    void requestCarriesSystemPromptUserMessageAndToolSpecifications() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from("你好，我可以帮你查工单或创建工单。"))
                .build();

        decider.decide("你能做什么", List.of());

        ChatRequest request = chatModel.lastRequest;
        assertThat(request.messages()).hasSize(2);
        assertThat(request.messages().get(0)).isInstanceOf(SystemMessage.class);
        assertThat(request.messages().get(1)).isInstanceOf(UserMessage.class);

        List<ToolSpecification> specs = request.toolSpecifications();
        assertThat(specs).extracting(ToolSpecification::name)
                .containsExactlyInAnyOrder("createTicket", "getMyTickets", "knowledgeSearch");
        ToolSpecification create = specs.stream()
                .filter(s -> s.name().equals("createTicket")).findFirst().orElseThrow();
        assertThat(create.description()).isEqualTo("stub tool createTicket");
        assertThat(create.parameters().properties()).containsKey("title");
    }

    @Test
    void plainTextReplyBecomesFinishDecision() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from("  我可以帮你排查故障、查询或创建工单。  "))
                .tokenUsage(new TokenUsage(40, 12))
                .build();

        AgentDecision decision = decider.decide("你能做什么", List.of());

        assertThat(decision.done()).isTrue();
        assertThat(decision.tool()).isNull();
        assertThat(decision.intent()).isEqualTo("FINISH");
        assertThat(decision.answer()).isEqualTo("我可以帮你排查故障、查询或创建工单。");
        assertThat(decision.totalTokens()).isEqualTo(52);
    }

    @Test
    void unknownToolReturnsError() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                        .id("call-9").name("dropDatabase").arguments("{}").build()))
                .build();

        AgentDecision decision = decider.decide("删库", List.of());

        assertThat(decision.done()).isTrue();
        assertThat(decision.tool()).isNull();
        assertThat(decision.answer()).contains("无法");
    }

    @Test
    void modelExceptionReturnsErrorInsteadOfThrowing() {
        chatModel.failure = new IllegalStateException("timeout");

        AgentDecision decision = decider.decide("你好", List.of());

        assertThat(decision.done()).isTrue();
        assertThat(decision.intent()).isEqualTo("ERROR");
        assertThat(decision.answer()).contains("模型调用失败");
        assertThat(decision.totalTokens()).isZero();
    }

    @Test
    void missingTokenUsageIsTreatedAsZero() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from("好的"))
                .build();

        AgentDecision decision = decider.decide("谢谢", List.of());

        assertThat(decision.inputTokens()).isZero();
        assertThat(decision.outputTokens()).isZero();
    }

    @Test
    void historyIsRebuiltAsToolCallAndToolResultMessages() {
        chatModel.response = ChatResponse.builder()
                .aiMessage(AiMessage.from("已为你创建工单。"))
                .build();

        Map<String, Object> args = Map.of("title", "网络故障");
        Map<String, Object> observation = Map.of("success", true, "data", Map.of("ticketNo", "T-1"));
        AgentStep decisionStep = step(10L, 1, null, StepType.DECISION, "createTicket",
                args, null, StepStatus.SUCCEEDED, null);
        AgentStep toolStep = step(11L, 2, 10L, StepType.TOOL, "createTicket",
                args, observation, StepStatus.SUCCEEDED, "42:2");

        decider.decide("帮我提交一张网络故障工单", List.of(decisionStep, toolStep));

        List<ChatMessage> messages = chatModel.lastRequest.messages();
        assertThat(messages).hasSize(4);
        assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(messages.get(1)).isInstanceOf(UserMessage.class);

        assertThat(messages.get(2)).isInstanceOf(AiMessage.class);
        AiMessage assistant = (AiMessage) messages.get(2);
        assertThat(assistant.hasToolExecutionRequests()).isTrue();
        ToolExecutionRequest call = assistant.toolExecutionRequests().get(0);
        assertThat(call.name()).isEqualTo("createTicket");
        assertThat(call.id()).isEqualTo("call-1");
        assertThat(call.arguments()).contains("网络故障");

        assertThat(messages.get(3)).isInstanceOf(ToolExecutionResultMessage.class);
        ToolExecutionResultMessage toolResult = (ToolExecutionResultMessage) messages.get(3);
        assertThat(toolResult.toolName()).isEqualTo("createTicket");
        assertThat(toolResult.id()).isEqualTo("call-1");
        assertThat(toolResult.text()).contains("T-1");
    }

    // ------------------------------------------------------------------

    private static AgentStep step(Long id, int stepNo, Long parentId, StepType type,
                                  String actionName, Map<String, Object> args,
                                  Map<String, Object> observation, StepStatus status,
                                  String idempotencyKey) {
        return new AgentStep(id, 42L, stepNo, parentId, type, "summary", "INTENT",
                actionName, args, observation, status, idempotencyKey, 1,
                null, null, null, null, Instant.now(), Instant.now());
    }

    /** 可编程的 ChatModel stub：记录最后一次请求，返回预设响应或抛出预设异常。 */
    private static class StubChatModel implements ChatModel {
        ChatRequest lastRequest;
        ChatResponse response;
        RuntimeException failure;

        @Override
        public ChatResponse chat(ChatRequest request) {
            this.lastRequest = request;
            if (failure != null) {
                throw failure;
            }
            return response;
        }
    }

    private static class StubTool implements Tool {
        private final String name;
        private final String schema;

        StubTool(String name, String schema) {
            this.name = name;
            this.schema = schema;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return "stub tool " + name;
        }

        @Override
        public String parameterSchema() {
            return schema;
        }

        @Override
        public ToolResult execute(ToolContext context, Map<String, Object> args) {
            return ToolResult.ok(Map.of());
        }
    }
}
