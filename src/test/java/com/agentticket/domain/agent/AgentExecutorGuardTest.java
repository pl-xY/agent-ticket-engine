package com.agentticket.domain.agent;

import com.agentticket.agent.recovery.FaultInjectionService;
import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.agent.tool.ToolResult;
import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;
import com.agentticket.common.exception.ActiveRunLimitException;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.common.security.UserLookup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentExecutor 硬约束与幂等行为的单元测试（不依赖数据库与真实模型）。
 *
 * <p>覆盖：Token 预算、截止时间、工具超时转人工、单用户并发 run 上限、
 * 请求级幂等重放与 finalAnswer 持久化。
 */
class AgentExecutorGuardTest {

    private AgentRunRepository runRepository;
    private AgentStepRepository stepRepository;
    private AgentDecider decider;
    private ToolRegistry toolRegistry;
    private UserLookup userLookup;
    private FaultInjectionService faultInjection;
    private AgentExecutor executor;

    /** 模拟 agent_run 当前行，用于 thenAnswer 维护状态推进。 */
    private final AtomicReference<AgentRun> currentRun = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        runRepository = mock(AgentRunRepository.class);
        stepRepository = mock(AgentStepRepository.class);
        decider = mock(AgentDecider.class);
        toolRegistry = mock(ToolRegistry.class);
        userLookup = mock(UserLookup.class);
        faultInjection = new FaultInjectionService();
        faultInjection.disarm();
        CurrentUserContext.set(new CurrentUser(1L, "alice", Set.of("EMPLOYEE")));
    }

    @AfterEach
    void tearDown() {
        CurrentUserContext.clear();
        if (executor != null) {
            executor.shutdown();
        }
    }

    private AgentExecutor executorWith(AgentProperties properties) {
        executor = new AgentExecutor(properties, decider, toolRegistry, runRepository,
                stepRepository, userLookup, faultInjection);
        return executor;
    }

    private static AgentProperties props(int tokenBudget, int timeoutSeconds, int maxActive) {
        return new AgentProperties(8, 3, tokenBudget, 120, timeoutSeconds, maxActive);
    }

    // ------------------------------------------------------------------
    // 约束
    // ------------------------------------------------------------------

    @Test
    void tokenBudgetIsEnforcedAndUsageIsPersisted() {
        executorWith(props(1000, 30, 1));
        stubRunStore();

        AgentDecision expensive = AgentDecision.callTool(
                "CREATE_TICKET", "createTicket", Map.of("title", "网络故障"), "调用工具")
                .withUsage(900, 300);
        when(decider.decide(anyString(), any())).thenReturn(expensive);
        when(stepRepository.insertDecision(eq(42L), eq(1), eq(expensive))).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, "createTicket")));

        AgentExecutor.AgentRunResult result =
                executor.execute("session-1", "帮我提交一张网络故障工单");

        assertThat(result.status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.answer()).contains("Token budget exceeded");
        verify(runRepository).addTokens(42L, 1200);
        verify(runRepository).finish(eq(42L), eq(RunStatus.FAILED), anyInt(),
                contains("1200/1000"), isNull());
        // 预算耗尽后不得再执行工具
        verify(stepRepository, never()).insertToolRunning(anyLong(), anyInt(), any(), any(), any(), any());
    }

    @Test
    void deadlineIsEnforcedBeforeNextDecision() {
        executorWith(props(1000, 30, 1));
        AgentRun expired = new AgentRun(42L, "R1", 1L, null, "帮我建单", RunStatus.RUNNING,
                null, 0, 0, 1000, Instant.now().minusSeconds(5), null, null, 1,
                null, Instant.now(), null);
        when(runRepository.create(anyString(), eq(1L), any(), any(), anyInt(), any(Instant.class), any()))
                .thenReturn(42L);
        when(runRepository.findById(42L)).thenReturn(Optional.of(expired));
        when(runRepository.start(eq(42L), anyInt())).thenReturn(1);

        AgentExecutor.AgentRunResult result = executor.execute("session-1", "帮我建单");

        assertThat(result.status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.answer()).contains("deadline exceeded");
        verify(decider, never()).decide(anyString(), any());
        verify(runRepository).finish(eq(42L), eq(RunStatus.FAILED), eq(1),
                contains("Run deadline exceeded"), isNull());
    }

    @Test
    void toolTimeoutMarksUnknownAndEscalatesToManualIntervention() {
        executorWith(props(1000, 1, 1));
        stubRunStore();

        Map<String, Object> args = Map.of("title", "网络故障");
        AgentDecision call = AgentDecision.callTool("CREATE_TICKET", "createTicket", args, "调用工具");
        when(decider.decide(anyString(), any())).thenReturn(call);
        when(stepRepository.insertDecision(eq(42L), eq(1), eq(call))).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, "createTicket")));
        when(stepRepository.insertToolRunning(eq(42L), eq(2), eq(100L), eq("createTicket"), eq(args), eq("42:2")))
                .thenReturn(200L);

        Tool slowTool = mock(Tool.class);
        when(slowTool.execute(any(), any())).thenAnswer(inv -> {
            Thread.sleep(5_000L);
            return ToolResult.ok(Map.of());
        });
        when(toolRegistry.get("createTicket")).thenReturn(slowTool);

        AgentExecutor.AgentRunResult result = executor.execute("session-1", "帮我提交一张网络故障工单");

        assertThat(result.status()).isEqualTo(RunStatus.WAITING_APPROVAL);
        verify(stepRepository).markUnknown(eq(200L), contains("timed out"));
        verify(stepRepository, never()).markSucceeded(eq(200L), any(), any());
        verify(runRepository).finish(eq(42L), eq(RunStatus.WAITING_APPROVAL), anyInt(),
                contains("Tool timeout"), isNull());
    }

    @Test
    void activeRunLimitRejectsNewRun() {
        executorWith(props(1000, 30, 1));
        when(runRepository.create(anyString(), eq(1L), any(), any(), anyInt(), any(), any()))
                .thenThrow(new ActiveRunLimitException("Too many active runs"));

        assertThatThrownBy(() -> executor.execute("session-1", "帮我建单"))
                .isInstanceOf(ActiveRunLimitException.class)
                .hasMessageContaining("Too many active runs");
        verify(decider, never()).decide(anyString(), any());
    }

    // ------------------------------------------------------------------
    // 请求级幂等
    // ------------------------------------------------------------------

    @Test
    void sameRequestKeyReplaysExistingRunWithoutExecuting() {
        executorWith(props(1000, 30, 1));
        AgentRun finished = new AgentRun(77L, "R-OLD", 1L, "s", "帮我建单", RunStatus.SUCCEEDED,
                "CREATE_TICKET", 2, 150, 1000, Instant.now(), "req-1", "已为你创建工单 T-1",
                4, null, Instant.now(), Instant.now());
        when(runRepository.findByUserAndRequestKey(1L, "req-1")).thenReturn(Optional.of(finished));

        AgentExecutor.AgentRunResult result = executor.execute("s", "帮我建单", "req-1");

        assertThat(result.runId()).isEqualTo(77L);
        assertThat(result.runNo()).isEqualTo("R-OLD");
        assertThat(result.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.answer()).isEqualTo("已为你创建工单 T-1");
        verify(runRepository, never()).create(anyString(), anyLong(), any(), any(), anyInt(),
                any(Instant.class), any());
        verify(decider, never()).decide(anyString(), any());
    }

    @Test
    void requestKeyIsPersistedAndFinalAnswerIsStored() {
        executorWith(props(1000, 30, 1));
        stubRunStore();
        when(runRepository.findByUserAndRequestKey(1L, "req-2")).thenReturn(Optional.empty());
        when(runRepository.countActiveByUser(1L)).thenReturn(0);

        AgentDecision finish = AgentDecision.finish("好的，已受理。");
        when(decider.decide(anyString(), any())).thenReturn(finish);
        when(stepRepository.insertDecision(eq(42L), eq(1), eq(finish))).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, null)));

        AgentExecutor.AgentRunResult result = executor.execute("s", "帮我建单", "req-2");

        assertThat(result.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(result.answer()).isEqualTo("好的，已受理。");
        verify(runRepository).create(anyString(), eq(1L), eq("s"), eq("帮我建单"), eq(1000),
                any(Instant.class), eq("req-2"));
        verify(runRepository).finish(eq(42L), eq(RunStatus.SUCCEEDED), anyInt(), isNull(), eq("好的，已受理。"));
    }

    @Test
    void concurrentDuplicateRequestFallsBackToExistingRun() {
        executorWith(props(1000, 30, 1));
        AgentRun winner = new AgentRun(88L, "R-WIN", 1L, "s", "帮我建单", RunStatus.RUNNING,
                null, 0, 0, 1000, Instant.now(), "req-3", null, 1,
                null, Instant.now(), null);
        when(runRepository.findByUserAndRequestKey(1L, "req-3"))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(runRepository.countActiveByUser(1L)).thenReturn(0);
        when(runRepository.create(anyString(), eq(1L), any(), any(), anyInt(), any(Instant.class), eq("req-3")))
                .thenThrow(new DuplicateKeyException("uk_agent_run_user_request"));

        AgentExecutor.AgentRunResult result = executor.execute("s", "帮我建单", "req-3");

        assertThat(result.runId()).isEqualTo(88L);
        assertThat(result.status()).isEqualTo(RunStatus.RUNNING);
        assertThat(result.answer()).contains("已受理");
        verify(decider, never()).decide(anyString(), any());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    @Test
    void modelCannotOverrideNegatedRequest() {
        executorWith(props(1000, 30, 1));
        stubRunStore();
        var decision = AgentDecision.callTool("CREATE_TICKET", "createTicket", Map.of(), "create");
        when(decider.decide(anyString(), any())).thenReturn(decision);
        when(stepRepository.insertDecision(42L, 1, decision)).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, "createTicket")));
        assertThat(executor.execute("s", "不要报修").status()).isEqualTo(RunStatus.FAILED);
        verify(stepRepository, never()).insertToolRunning(anyLong(), anyInt(), any(), any(), any(), any());
    }

    @Test
    void finalAnswerCannotExceedBudget() {
        executorWith(props(1000, 30, 1));
        stubRunStore();
        var decision = AgentDecision.finish("done").withUsage(999, 2);
        when(decider.decide(anyString(), any())).thenReturn(decision);
        when(stepRepository.insertDecision(42L, 1, decision)).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, null)));
        assertThat(executor.execute("s", "你好").status()).isEqualTo(RunStatus.FAILED);
    }

    @Test
    void lastDecisionSlotCannotStartAnotherTool() {
        executorWith(new AgentProperties(1, 1, 1000, 120, 30, 1));
        stubRunStore();
        var decision = AgentDecision.callTool("CREATE_TICKET", "createTicket", Map.of(), "create");
        when(decider.decide(anyString(), any())).thenReturn(decision);
        when(stepRepository.insertDecision(42L, 1, decision)).thenReturn(100L);
        when(stepRepository.findById(100L)).thenReturn(Optional.of(decisionStep(100L, 1, "createTicket")));
        assertThat(executor.execute("s", "我要报修").answer()).contains("Max steps exceeded");
        verify(stepRepository, never()).insertToolRunning(anyLong(), anyInt(), any(), any(), any(), any());
    }

    private void stubRunStore() {
        currentRun.set(null);
        when(runRepository.create(anyString(), eq(1L), any(), any(), anyInt(), any(Instant.class), any()))
                .thenAnswer(inv -> {
                    currentRun.set(new AgentRun(42L, inv.getArgument(0), 1L,
                            inv.getArgument(2), inv.getArgument(3), RunStatus.PENDING,
                            null, 0, 0, inv.getArgument(4), inv.getArgument(5),
                            inv.getArgument(6), null, 0, null, Instant.now(), null));
                    return 42L;
                });
        when(runRepository.findById(42L)).thenAnswer(inv -> Optional.ofNullable(currentRun.get()));
        when(runRepository.start(eq(42L), anyInt())).thenAnswer(inv -> {
            AgentRun r = currentRun.get();
            currentRun.set(copy(r, RunStatus.RUNNING, r.totalTokens(), r.version() + 1, null, null));
            return 1;
        });
        when(runRepository.advanceStep(eq(42L), anyInt())).thenAnswer(inv -> {
            AgentRun r = currentRun.get();
            currentRun.set(copy(r, r.status(), r.totalTokens(), r.version() + 1, null, null));
            return 1;
        });
        when(runRepository.addTokens(eq(42L), anyInt())).thenAnswer(inv -> {
            AgentRun r = currentRun.get();
            int delta = inv.getArgument(1);
            currentRun.set(copy(r, r.status(), r.totalTokens() + delta, r.version(), null, null));
            return 1;
        });
        when(runRepository.finish(eq(42L), any(), anyInt(), any(), any())).thenAnswer(inv -> {
            AgentRun r = currentRun.get();
            currentRun.set(copy(r, inv.getArgument(1), r.totalTokens(), r.version() + 1,
                    inv.getArgument(3), inv.getArgument(4)));
            return 1;
        });
    }

    private static AgentRun copy(AgentRun r, RunStatus status, int tokens, int version,
                                 String error, String answer) {
        return new AgentRun(r.id(), r.runNo(), r.userId(), r.sessionId(), r.userMessage(),
                status, r.intent(), r.currentStep(), tokens, r.tokenBudget(), r.deadline(),
                r.requestKey(), answer != null ? answer : r.finalAnswer(), version,
                error != null ? error : r.errorMessage(), r.createdAt(), r.finishedAt());
    }

    private static AgentStep decisionStep(long id, int stepNo, String tool) {
        return new AgentStep(id, 42L, stepNo, null, StepType.DECISION, "summary", "INTENT",
                tool, null, null, StepStatus.SUCCEEDED, null, 1,
                null, null, null, null, Instant.now(), Instant.now());
    }
}
