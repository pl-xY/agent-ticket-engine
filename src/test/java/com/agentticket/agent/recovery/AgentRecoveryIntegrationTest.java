package com.agentticket.agent.recovery;

import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.domain.agent.AgentExecutor;
import com.agentticket.domain.agent.AgentRunRepository;
import com.agentticket.domain.agent.AgentStep;
import com.agentticket.domain.agent.AgentStepRepository;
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

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 恢复协议的集成测试。
 *
 * <p>这个测试验证的是整个项目最核心的一句话：
 * <b>工具已经写库、step 还没更新时崩溃，恢复后不能出现第二张工单。</b>
 */
@SpringBootTest(properties = {
        "app.recovery.enabled=false",
        "app.llm.api-key="
})
@Testcontainers(disabledWithoutDocker = true)
class AgentRecoveryIntegrationTest {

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
    private AgentStepRepository stepRepository;
    @Autowired
    private FaultInjectionService faultInjection;
    @Autowired
    private JdbcTemplate jdbc;

    private Long aliceId;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM ticket_log");
        jdbc.update("DELETE FROM ticket");
        jdbc.update("DELETE FROM agent_step");
        jdbc.update("DELETE FROM agent_run");
        faultInjection.disarm();

        aliceId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'alice'", Long.class);
        CurrentUserContext.set(new CurrentUser(aliceId, "alice", Set.of("EMPLOYEE")));
    }

    @AfterEach
    void tearDown() {
        CurrentUserContext.clear();
        faultInjection.disarm();
    }

    @Test
    void crashAfterToolThenRecoverShouldNotDuplicateTicket() {
        // 1. 让下一次工具执行成功后模拟崩溃
        faultInjection.arm();

        AgentExecutor.AgentRunResult result =
                agentExecutor.execute("session-1", "帮我提交一张网络故障工单");

        // 2. 崩溃：run / step 都留在 RUNNING，但工单已经写进数据库
        assertThat(result.status()).isEqualTo(RunStatus.RUNNING);
        assertThat(countTickets()).isEqualTo(1);

        List<AgentStep> steps = stepRepository.findByRun(result.runId());
        assertThat(steps).anyMatch(s ->
                s.stepType() == StepType.TOOL && s.status() == StepStatus.RUNNING);

        // 3. 恢复：先按幂等键对账，不应该再次执行 createTicket
        AgentRecoveryService.RecoveryOutcome outcome =
                recoveryService.recover(result.runId());

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.RESUMED);
        assertThat(countTickets()).isEqualTo(1);
        assertThat(runRepository.findById(result.runId()).orElseThrow().status())
                .isEqualTo(RunStatus.SUCCEEDED);
        assertThat(stepRepository.findByRun(result.runId()))
                .noneMatch(s -> s.status() == StepStatus.RUNNING);
    }

    @Test
    void recoveringTwiceShouldBeIdempotent() {
        faultInjection.arm();
        AgentExecutor.AgentRunResult result =
                agentExecutor.execute("session-2", "帮我提交一张网络故障工单");
        assertThat(countTickets()).isEqualTo(1);

        // 第一次恢复后 run 已 SUCCEEDED；第二次必须直接跳过
        recoveryService.recover(result.runId());
        recoveryService.recover(result.runId());

        assertThat(countTickets()).isEqualTo(1);
        assertThat(runRepository.findById(result.runId()).orElseThrow().status())
                .isEqualTo(RunStatus.SUCCEEDED);
    }

    private int countTickets() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM ticket", Integer.class);
        return count == null ? 0 : count;
    }
}