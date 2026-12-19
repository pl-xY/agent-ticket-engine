package com.agentticket.domain.eval;

import com.agentticket.domain.agent.AgentDecider;
import com.agentticket.domain.agent.AgentDecision;
import com.agentticket.domain.agent.RuleBasedAgentDecider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 决策评测：不需要数据库，评的是"当前规则决策器的工具选择能力"。
 *
 * <p>阈值设 0.95 而不是 1.0：规则决策器本来就是演示降级实现，
 * 允许极少数边界用例失败，但大面积漂移必须被测试卡住。
 */
class DecisionEvalTest {

    private final AgentDecider decider = new RuleBasedAgentDecider();
    private final List<EvalCase> cases = EvalCaseLoader.load();

    @Test
    void shouldLoadThirtyCasesCoveringFourCategories() {
        assertThat(cases).hasSizeGreaterThanOrEqualTo(30);
        assertThat(cases).extracting(EvalCase::category)
                .contains("knowledge", "query", "create", "finish");
    }

    @Test
    void toolSelectionAccuracyShouldBeAtLeast95Percent() {
        int correct = 0;
        for (EvalCase evalCase : cases) {
            AgentDecision decision = decider.decide(evalCase.message(), List.of());
            String actualTool = decision.done() ? null : decision.tool();
            if (Objects.equals(evalCase.expectedTool(), actualTool)) {
                correct++;
            }
        }
        double accuracy = (double) correct / cases.size();
        assertThat(accuracy)
                .as("tool selection accuracy, wrong cases: %s", wrongToolCases())
                .isGreaterThanOrEqualTo(0.95);
    }

    @Test
    void intentAccuracyShouldBeAtLeast95Percent() {
        int correct = 0;
        for (EvalCase evalCase : cases) {
            AgentDecision decision = decider.decide(evalCase.message(), List.of());
            if (Objects.equals(evalCase.expectedIntent(), decision.intent())) {
                correct++;
            }
        }
        double accuracy = (double) correct / cases.size();
        assertThat(accuracy)
                .as("intent accuracy, wrong cases: %s", wrongIntentCases())
                .isGreaterThanOrEqualTo(0.95);
    }

    @Test
    void refusesNegationAndPrioritizesExplicitCreateOverKnowledge() {
        for (String message : List.of("不要报修", "先别帮我建单", "不需要提交工单", "网络故障",
                "如何报修？", "我的报修记录", "不要建单，只想查询我的工单")) {
            assertThat(decider.decide(message, List.of()).tool()).as(message).isNotEqualTo("createTicket");
        }
        assertThat(decider.decide("网络连不上，请直接报修", List.of()).tool()).isEqualTo("createTicket");
    }

    private List<String> wrongToolCases() {
        return cases.stream().filter(evalCase -> {
            AgentDecision decision = decider.decide(evalCase.message(), List.of());
            String actualTool = decision.done() ? null : decision.tool();
            return !Objects.equals(evalCase.expectedTool(), actualTool);
        }).map(evalCase -> evalCase.id() + ":" + evalCase.message()).toList();
    }

    private List<String> wrongIntentCases() {
        return cases.stream()
                .filter(evalCase -> !Objects.equals(evalCase.expectedIntent(),
                        decider.decide(evalCase.message(), List.of()).intent()))
                .map(evalCase -> evalCase.id() + ":" + evalCase.message())
                .toList();
    }
}