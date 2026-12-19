package com.agentticket.agent.recovery;

import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolContext;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.agent.tool.ToolResult;
import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.UserLookup;
import com.agentticket.domain.agent.AgentExecutor;
import com.agentticket.domain.agent.AgentRun;
import com.agentticket.domain.agent.AgentRunRepository;
import com.agentticket.domain.agent.AgentStep;
import com.agentticket.domain.agent.AgentStepRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 恢复协议分支测试：对账命中 / 对账未命中重试 / 只读工具重试 / 不支持对账转人工。
 *
 * <p>不依赖数据库：验证恢复服务完全通过 Tool 声明的能力工作，
 * 不再硬编码任何业务表。
 */
class RecoveryProtocolTest {

    private static final long RUN_ID = 42L;
    private static final long STEP_ID = 200L;
    private static final String TOOL = "createTicket";
    private static final String KEY = "42:2";
    private static final Map<String, Object> ARGS = Map.of("title", "网络故障");

    private AgentRunRepository runRepository;
    private AgentStepRepository stepRepository;
    private ToolRegistry toolRegistry;
    private AgentExecutor agentExecutor;
    private UserLookup userLookup;
    private Tool tool;
    private AgentRecoveryService recoveryService;

    private AgentRun runningRun;

    @BeforeEach
    void setUp() throws Exception {
        runRepository = mock(AgentRunRepository.class);
        stepRepository = mock(AgentStepRepository.class);
        toolRegistry = mock(ToolRegistry.class);
        agentExecutor = mock(AgentExecutor.class);
        userLookup = mock(UserLookup.class);
        tool = mock(Tool.class);

        runningRun = new AgentRun(RUN_ID, "R1", 1L, "s", "帮我提交一张网络故障工单",
                RunStatus.RUNNING, null, 2, 0, 1000, Instant.now().plusSeconds(120),
                null, null, 3, null, Instant.now(), null);

        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(runningRun));
        when(runRepository.acquireForRecovery(RUN_ID, 3)).thenReturn(1);
        when(toolRegistry.contains(TOOL)).thenReturn(true);
        when(toolRegistry.get(TOOL)).thenReturn(tool);
        when(tool.name()).thenReturn(TOOL);
        when(stepRepository.markSucceeded(eq(STEP_ID), any(), any())).thenReturn(1);
        when(userLookup.require(1L)).thenReturn(new CurrentUser(1L, "alice", Set.of("EMPLOYEE")));

        when(agentExecutor.executeTool(eq(tool), any(), any(), any())).thenAnswer(invocation ->
                tool.execute(invocation.getArgument(1), invocation.getArgument(2)));
        recoveryService = new AgentRecoveryService(
                runRepository, stepRepository, toolRegistry, agentExecutor, userLookup);
    }

    @Test
    void reconcileHitMarksStepSucceededWithoutReExecutingTool() {
        stubPendingTool(StepStatus.RUNNING);
        Map<String, Object> observation = Map.of("success", true, "reconciled", true,
                "data", Map.of("ticketNo", "T-1"));
        when(tool.supportsReconciliation()).thenReturn(true);
        when(tool.reconcile(KEY)).thenReturn(Optional.of(observation));

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.RESUMED);
        verify(stepRepository).markSucceeded(STEP_ID, observation, null);
        verify(tool, never()).execute(any(), any());
        verify(agentExecutor).resume(RUN_ID);
    }

    @Test
    void reconcileMissRetriesWithSameIdempotencyKey() {
        stubPendingTool(StepStatus.RUNNING);
        when(tool.supportsReconciliation()).thenReturn(true);
        when(tool.reconcile(KEY)).thenReturn(Optional.empty());
        when(stepRepository.resetToRunning(STEP_ID)).thenReturn(1);
        when(tool.execute(any(ToolContext.class), eq(ARGS)))
                .thenReturn(ToolResult.ok(Map.of("ticketNo", "T-NEW")));

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.RESUMED);
        verify(stepRepository).markFailed(eq(STEP_ID), contains("no business side effect"), isNull());
        verify(stepRepository).resetToRunning(STEP_ID);
        verify(tool).execute(
                eq(new ToolContext(RUN_ID, 2, new CurrentUser(1L, "alice", Set.of("EMPLOYEE")), KEY)),
                eq(ARGS));
        verify(stepRepository).markSucceeded(eq(STEP_ID),
                org.mockito.ArgumentMatchers.argThat(obs -> obs != null && Boolean.TRUE.equals(obs.get("retried"))),
                any());
        verify(agentExecutor).resume(RUN_ID);
    }

    @Test
    void readOnlyToolIsRetriedDirectly() {
        stubPendingTool(StepStatus.RUNNING);
        when(tool.supportsReconciliation()).thenReturn(false);
        when(tool.safeToRetry()).thenReturn(true);
        when(stepRepository.resetToRunning(STEP_ID)).thenReturn(1);
        when(tool.execute(any(ToolContext.class), eq(ARGS)))
                .thenReturn(ToolResult.ok(Map.of("count", 1)));

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.RESUMED);
        verify(tool, never()).reconcile(any());
        verify(stepRepository).markFailed(eq(STEP_ID), contains("read-only tool"), isNull());
        verify(agentExecutor).resume(RUN_ID);
    }

    @Test
    void toolWithoutReconciliationSupportEscalatesToManualIntervention() {
        stubPendingTool(StepStatus.RUNNING);
        when(tool.supportsReconciliation()).thenReturn(false);
        when(tool.safeToRetry()).thenReturn(false);

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.MANUAL_INTERVENTION);
        verify(stepRepository).markUnknown(eq(STEP_ID), contains("does not support reconciliation"));
        verify(runRepository).finish(eq(RUN_ID), eq(RunStatus.WAITING_APPROVAL), eq(3),
                contains("Manual intervention required"), isNull());
        verify(tool, never()).execute(any(), any());
        verify(agentExecutor, never()).resume(anyLong());
    }

    @Test
    void unknownStepStatusEscalatesToManualIntervention() {
        stubPendingTool(StepStatus.UNKNOWN);

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.MANUAL_INTERVENTION);
        verify(tool, never()).reconcile(any());
        verify(tool, never()).execute(any(), any());
        verify(agentExecutor, never()).resume(anyLong());
    }

    @Test
    void changedStepDuringReconciliationDoesNotResume() {
        stubPendingTool(StepStatus.RUNNING);
        when(tool.supportsReconciliation()).thenReturn(true);
        when(tool.reconcile(KEY)).thenReturn(Optional.of(Map.of("success", true)));
        when(stepRepository.markSucceeded(eq(STEP_ID), any(), any())).thenReturn(0);
        assertThat(recoveryService.recover(RUN_ID)).isEqualTo(AgentRecoveryService.RecoveryOutcome.SKIPPED);
        verify(agentExecutor, never()).resume(anyLong());
    }

    @Test
    void lostTakeoverRaceIsSkipped() {
        when(runRepository.acquireForRecovery(RUN_ID, 3)).thenReturn(0);

        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(RUN_ID);

        assertThat(outcome).isEqualTo(AgentRecoveryService.RecoveryOutcome.SKIPPED);
        verify(stepRepository, never()).findByRun(anyLong());
        verify(agentExecutor, never()).resume(anyLong());
    }

    // ------------------------------------------------------------------

    private void stubPendingTool(StepStatus status) {
        AgentStep decision = new AgentStep(100L, RUN_ID, 1, null, StepType.DECISION,
                "summary", "CREATE_TICKET", TOOL, ARGS, null, StepStatus.SUCCEEDED,
                null, 1, null, null, null, null, Instant.now(), Instant.now());
        AgentStep toolStep = new AgentStep(STEP_ID, RUN_ID, 2, 100L, StepType.TOOL,
                null, "CREATE_TICKET", TOOL, ARGS, null, status, KEY, 1,
                null, null, null, null, Instant.now(), null);
        when(stepRepository.findByRun(RUN_ID)).thenReturn(List.of(decision, toolStep));
    }
}
