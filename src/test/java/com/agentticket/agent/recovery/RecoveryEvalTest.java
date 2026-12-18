package com.agentticket.agent.recovery;

import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.domain.agent.AgentExecutor;
import com.agentticket.domain.agent.AgentRunRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 恢复成功率评测：用三个真实场景统计"恢复是否成功"。
 *
 * <p>成功定义：
 * <ul>
 *   <li>run 最终为 SUCCEEDED；</li>
 *   <li>工单数量符合预期（不重复建单）。</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "app.recovery.enabled=false",
        "app.llm.api-key="
})
@Testcontainers(disabledWithoutDocker = true)
class RecoveryEvalTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired
    private AgentExecutor agentExecutor;
    @Autowired
    private AgentRecoveryService recoveryService;
    @Autowired
    private AgentRunRepository runRepository;
    @Autowired
    private FaultInjectionService faultInjection;
    @Autowired
    private JdbcTemplate jdbc;

    private Long aliceId;

    @BeforeEach
    void setUp() {
        aliceId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'alice'", Long.class);
    }

    @AfterEach
    void tearDown() {
        CurrentUserContext.clear();
        faultInjection.disarm();
    }

    @Test
    void recoverySuccessRateShouldBeOneHundredPercent() {
        List<String> failedScenarios = new ArrayList<>();
        List<String> scenarios = List.of(
                "crash-after-tool",
                "recover-twice",
                "reconcile-then-retry"
        );
        int success = 0;

        for (String scenario : scenarios) {
            resetData();
            try {
                boolean ok = switch (scenario) {
                    case "crash-after-tool" -> crashAfterTool();
                    case "recover-twice" -> recoverTwice();
                    case "reconcile-then-retry" -> reconcileThenRetry();
                    default -> false;
                };
                if (ok) {
                    success++;
                } else {
                    failedScenarios.add(scenario);
                }
            } catch (Exception e) {
                failedScenarios.add(scenario + ":" + e.getMessage());
            }
        }

        double rate = (double) success / scenarios.size();
        assertThat(rate)
                .as("recovery success rate, failed: %s", failedScenarios)
                .isEqualTo(1.0);
    }

    private boolean crashAfterTool() {
        faultInjection.arm();
        AgentExecutor.AgentRunResult result =
                agentExecutor.execute("eval-1", "帮我提交一张网络故障工单");
        if (result.status() != RunStatus.RUNNING || countTickets() != 1) {
            return false;
        }

        recoveryService.recover(result.runId());

        return countTickets() == 1
                && runRepository.findById(result.runId()).orElseThrow().status()
                == RunStatus.SUCCEEDED;
    }

    private boolean recoverTwice() {
        faultInjection.arm();
        AgentExecutor.AgentRunResult result =
                agentExecutor.execute("eval-2", "帮我提交一张网络故障工单");
        if (countTickets() != 1) {
            return false;
        }

        recoveryService.recover(result.runId());
        recoveryService.recover(result.runId());

        return countTickets() == 1
                && runRepository.findById(result.runId()).orElseThrow().status()
                == RunStatus.SUCCEEDED;
    }

    /**
     * 模拟"工具开始执行但副作用没有发生"：先崩溃产生一条工单，然后删掉它，
     * 恢复时对账查不到，应该用同一个幂等键重试并补回 1 条。
     */
    private boolean reconcileThenRetry() {
        faultInjection.arm();
        AgentExecutor.AgentRunResult result =
                agentExecutor.execute("eval-3", "帮我提交一张网络故障工单");
        if (countTickets() != 1) {
            return false;
        }

        jdbc.update("DELETE FROM ticket_log");
        jdbc.update("DELETE FROM ticket");
        if (countTickets() != 0) {
            return false;
        }

        recoveryService.recover(result.runId());

        return countTickets() == 1
                && runRepository.findById(result.runId()).orElseThrow().status()
                == RunStatus.SUCCEEDED;
    }

    private void resetData() {
        jdbc.update("DELETE FROM ticket_log");
        jdbc.update("DELETE FROM ticket");
        jdbc.update("DELETE FROM agent_step");
        jdbc.update("DELETE FROM agent_run");
        faultInjection.disarm();
        CurrentUserContext.set(new CurrentUser(aliceId, "alice", Set.of("EMPLOYEE")));
    }

    private int countTickets() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM ticket", Integer.class);
        return count == null ? 0 : count;
    }
}