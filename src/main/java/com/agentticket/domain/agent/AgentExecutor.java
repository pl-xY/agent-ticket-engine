package com.agentticket.domain.agent;

import com.agentticket.agent.recovery.FaultInjectionService;
import com.agentticket.agent.recovery.SimulatedCrashException;
import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolContext;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.agent.tool.ToolResult;
import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.enums.StepType;
import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.exception.ActiveRunLimitException;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.common.security.UserLookup;
import jakarta.annotation.PreDestroy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Agent 执行引擎：整个项目最核心的一段代码。
 *
 * <p>执行顺序不可调换：
 * <pre>
 * 1. 创建 run（PENDING）并推进为 RUNNING
 * 2. 循环：检查截止时间与 Token 预算 → DECISION 落库 → 若 done 则收尾
 * 3. TOOL：先 insertToolRunning（status=RUNNING + 幂等键），再执行工具（带超时）
 * 4. 工具执行完：markSucceeded / markFailed；超时：markUnknown + 转人工
 * 5. 崩溃点若在 3 和 4 之间，恢复流程会通过幂等键反查业务表
 * </pre>
 *
 * <p><b>注意：本方法不能整体包在 @Transactional 里。</b>否则 RUNNING 状态不会提前
 * 提交，进程崩溃后数据库里根本看不到"开始执行"的记录，恢复机制就失效了。
 * 每个 Repository 方法各自独立提交，这是有意为之。
 */
@Service
public class AgentExecutor {

    private static final AtomicInteger TOOL_THREAD_SEQ = new AtomicInteger();

    private final AgentProperties properties;
    private final AgentDecider decider;
    private final ToolRegistry toolRegistry;
    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final UserLookup userLookup;
    private final FaultInjectionService faultInjection;
    /** 工具执行线程池：用于给 Tool 调用施加超时上限，线程设为守护线程避免阻塞停机。 */
    private final ExecutorService toolPool;

    public AgentExecutor(AgentProperties properties,
                         AgentDecider decider,
                         ToolRegistry toolRegistry,
                         AgentRunRepository runRepository,
                         AgentStepRepository stepRepository,
                         UserLookup userLookup,
                         FaultInjectionService faultInjection) {
        this.properties = properties;
        this.decider = decider;
        this.toolRegistry = toolRegistry;
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
        this.userLookup = userLookup;
        this.faultInjection = faultInjection;
        this.toolPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "agent-tool-" + TOOL_THREAD_SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        toolPool.shutdownNow();
    }

    /** 正常入口：创建 run 并执行（不带请求级幂等键）。 */
    public AgentRunResult execute(String sessionId, String userMessage) {
        return execute(sessionId, userMessage, null);
    }

    /**
     * 正常入口：创建 run 并执行。
     *
     * @param requestKey 请求级幂等键（Idempotency-Key 请求头），可为空。
     *                   同一用户携带相同 key 重复提交时，不会创建新 run，
     *                   直接返回首次 run 的结果。
     */
    public AgentRunResult execute(String sessionId, String userMessage, String requestKey) {
        CurrentUser user = CurrentUserContext.require();
        String normalizedKey = normalizeRequestKey(requestKey);

        // ---- 请求级幂等：先查已有 run，避免客户端重试造成重复建单 ----
        if (normalizedKey != null) {
            Optional<AgentRun> existing = runRepository.findByUserAndRequestKey(user.id(), normalizedKey);
            if (existing.isPresent()) {
                return replay(existing.get());
            }
        }

        String runNo = generateRunNo();
        long runId;
        try {
            runId = runRepository.create(
                    runNo,
                    user.id(),
                    sessionId,
                    userMessage,
                    properties.tokenBudget(),
                    Instant.now().plusSeconds(properties.runTimeoutSeconds()),
                    normalizedKey);
        } catch (DuplicateKeyException | ActiveRunLimitException e) {
            if (normalizedKey == null) throw e;
            // 并发重复提交：唯一索引 (user_id, request_key) 兜底，返回已创建的 run
            AgentRun existing = runRepository.findByUserAndRequestKey(user.id(), normalizedKey)
                    .orElseThrow(() -> e);
            return replay(existing);
        }

        AgentRun created = runRepository.findById(runId).orElseThrow();
        if (runRepository.start(runId, created.version()) == 0) {
            throw new IllegalStateException("Run was started concurrently: " + runNo);
        }

        AgentRun running = runRepository.findById(runId).orElseThrow();
        return runLoop(running, user, new ArrayList<>());
    }

    /**
     * 恢复入口：run 已经是 RUNNING，且未完成的 TOOL 已由
     * {@code AgentRecoveryService} 对账处理完。这里只负责把循环接着跑完。
     */
    public AgentRunResult resume(long runId) {
        AgentRun run = runRepository.findById(runId).orElseThrow();
        CurrentUser user = userLookup.require(run.userId());
        List<AgentStep> history = new ArrayList<>(stepRepository.findByRun(runId));
        return runLoop(run, user, history);
    }

    private AgentRunResult runLoop(AgentRun run, CurrentUser user, List<AgentStep> history) {
        long runId = run.id();
        String runNo = run.runNo();
        String userMessage = run.userMessage() == null ? "" : run.userMessage();
        int stepNo = history.stream().mapToInt(AgentStep::stepNo).max().orElse(0);
        int tokensUsed = run.totalTokens();
        int budget = Math.min(run.tokenBudget(), properties.tokenBudget());
        String answer = null;

        try {
            while (true) {
                // 已提交的建单优先生成可信回执，即使恢复时已过期，也不再请求模型。
                for (AgentStep step : history) {
                    if (step.stepType() != StepType.TOOL || !"createTicket".equals(step.actionName())) continue;
                    Map<String, Object> obs = step.observation();
                    if (step.status() == StepStatus.SUCCEEDED && obs != null
                            && Boolean.TRUE.equals(obs.get("success"))
                            && obs.get("data") instanceof Map<?, ?> data
                            && data.get("ticketNo") instanceof String ticketNo && !ticketNo.isBlank()) {
                        String receipt = "已创建工单，工单号为 " + ticketNo;
                        safeFinish(runId, RunStatus.SUCCEEDED, null, receipt);
                        return new AgentRunResult(runId, runNo, RunStatus.SUCCEEDED, receipt);
                    }
                    return fail(runId, runNo, "未确认建单成功，请核对工单记录。");
                }
                if (stepNo >= properties.maxSteps()) {
                    return fail(runId, runNo, "Max steps exceeded: " + properties.maxSteps());
                }
                // ---- 0) 硬约束守卫：截止时间与 Token 预算，任何一项触发都必须收尾 ----
                if (run.deadline() != null && Instant.now().isAfter(run.deadline())) {
                    return fail(runId, runNo,
                            "Run deadline exceeded (" + properties.runTimeoutSeconds() + "s)");
                }
                if (tokensUsed >= budget) {
                    return fail(runId, runNo,
                            "Token budget exceeded: " + tokensUsed + "/" + budget);
                }

                // ---- 1) 决策 ----
                stepNo++;
                AgentDecision decision = decider.decide(userMessage, history);
                if (decision.totalTokens() > 0) {
                    tokensUsed += decision.totalTokens();
                    runRepository.addTokens(runId, decision.totalTokens());
                }
                long decisionStepId = stepRepository.insertDecision(runId, stepNo, decision);
                history.add(stepRepository.findById(decisionStepId).orElseThrow());

                if (run.deadline() != null && !Instant.now().isBefore(run.deadline())) {
                    return fail(runId, runNo, "Run deadline exceeded after decision");
                }
                if (tokensUsed > budget || (!decision.done() && tokensUsed == budget)) {
                    return fail(runId, runNo, "Token budget exceeded: " + tokensUsed + "/" + budget);
                }
                if ("ERROR".equals(decision.intent())) {
                    return fail(runId, runNo, decision.answer());
                }
                if (decision.done()) {
                    answer = decision.answer();
                    break;
                }
                if (stepNo >= properties.maxSteps()) {
                    return fail(runId, runNo, "Max steps exceeded: " + properties.maxSteps());
                }
                if ("createTicket".equals(decision.tool()) && !TicketIntent.allowsCreation(userMessage)) {
                    return fail(runId, runNo, "未明确授权建单，未创建工单。");
                }

                // ---- 2) 工具执行：先落 RUNNING，再执行 ----
                stepNo++;
                String idempotencyKey = runId + ":" + stepNo;
                long toolStepId = stepRepository.insertToolRunning(
                        runId, stepNo, decisionStepId,
                        decision.tool(), decision.args(), idempotencyKey);
                runRepository.advanceStep(runId, stepNo);

                long startedAt = System.currentTimeMillis();
                try {
                    Tool tool = toolRegistry.get(decision.tool());
                    ToolContext context = new ToolContext(runId, stepNo, user, idempotencyKey);

                    ToolResult result;
                    try {
                        result = executeTool(tool, context, decision.args(), run.deadline());
                    } catch (TimeoutException te) {
                        // 工具可能已经产生副作用也可能没有：按协议标记 UNKNOWN 并转人工
                        stepRepository.markUnknown(toolStepId,
                                "tool timed out or run deadline reached");
                        safeFinish(runId, RunStatus.WAITING_APPROVAL,
                                "Tool timeout, side effect unknown: " + decision.tool(), null);
                        return new AgentRunResult(runId, runNo, RunStatus.WAITING_APPROVAL,
                                "工具 " + decision.tool() + " 执行超时，副作用未知，已转人工处理。");
                    }

                    // 故障注入：副作用已经发生，但故意停在"未标记成功"的窗口期
                    if (faultInjection.consumeCrash()) {
                        throw new SimulatedCrashException(
                                "simulated crash after tool side effect, step=" + stepNo);
                    }

                    int latencyMs = (int) (System.currentTimeMillis() - startedAt);
                    Map<String, Object> observation = new LinkedHashMap<>();
                    observation.put("success", result.success());
                    observation.put("data", result.data());
                    observation.put("message", result.message());
                    stepRepository.markSucceeded(toolStepId, observation, latencyMs);
                    history.add(stepRepository.findById(toolStepId).orElseThrow());
                } catch (SimulatedCrashException e) {
                    // 关键：不能 markFailed，也不能收尾 run。
                    // step 保持 RUNNING，run 保持 RUNNING，交给恢复服务处理。
                    throw e;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    stepRepository.markUnknown(toolStepId, "interrupted while waiting for tool");
                    safeFinish(runId, RunStatus.WAITING_APPROVAL, "Tool result unknown after interruption", null);
                    return new AgentRunResult(runId, runNo, RunStatus.WAITING_APPROVAL,
                            "等待工具时被中断，结果待人工核实。");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    int latencyMs = (int) (System.currentTimeMillis() - startedAt);
                    stepRepository.markFailed(toolStepId, cause.getMessage(), latencyMs);
                    if (cause instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new IllegalStateException(cause.getMessage(), cause);
                } catch (Exception e) {
                    int latencyMs = (int) (System.currentTimeMillis() - startedAt);
                    stepRepository.markFailed(toolStepId, e.getMessage(), latencyMs);
                    throw e;
                }
            }

            if (answer == null) {
                return fail(runId, runNo, "Max steps exceeded: " + properties.maxSteps());
            }

            safeFinish(runId, RunStatus.SUCCEEDED, null, answer);
            return new AgentRunResult(runId, runNo, RunStatus.SUCCEEDED, answer);

        } catch (SimulatedCrashException e) {
            // 模拟崩溃：run / step 都保持在 RUNNING，等待恢复
            return new AgentRunResult(runId, runNo, RunStatus.RUNNING,
                    "模拟崩溃，run 保持 RUNNING，等待恢复");
        } catch (Exception e) {
            safeFinish(runId, RunStatus.FAILED, e.getMessage(), null);
            return new AgentRunResult(runId, runNo, RunStatus.FAILED,
                    "执行失败：" + e.getMessage());
        }
    }

    /** 正常执行和恢复重试共享剩余时间、用户身份和取消逻辑。 */
    public ToolResult executeTool(Tool tool, ToolContext context, Map<String, Object> args, Instant deadline)
            throws TimeoutException, ExecutionException, InterruptedException {
        long remaining = TimeUnit.SECONDS.toMillis(properties.toolTimeoutSeconds());
        if (deadline != null) {
            remaining = Math.min(remaining, Duration.between(Instant.now(), deadline).toMillis());
        }
        if (remaining <= 0) throw new TimeoutException("Run deadline exceeded");
        Future<ToolResult> future = toolPool.submit(() -> {
            if (deadline != null && !Instant.now().isBefore(deadline)) {
                throw new TimeoutException("Run deadline exceeded before dispatch");
            }
            return runToolWithUserContext(tool, context, args);
        });
        try {
            return future.get(remaining, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            future.cancel(true);
            throw e;
        }
    }

    /**
     * 在工具线程中恢复 CurrentUserContext：部分 Tool 经由 Service 间接依赖
     * ThreadLocal 身份（如 TicketService.getMine），而工具现在运行在独立线程上。
     */
    private ToolResult runToolWithUserContext(Tool tool, ToolContext context,
                                              Map<String, Object> args) {
        CurrentUserContext.set(context.user());
        try {
            return tool.execute(context, args);
        } finally {
            CurrentUserContext.clear();
        }
    }

    private AgentRunResult fail(long runId, String runNo, String reason) {
        safeFinish(runId, RunStatus.FAILED, reason, null);
        return new AgentRunResult(runId, runNo, RunStatus.FAILED, reason);
    }

    /**
     * 收尾时重新读取版本号，避免与 advanceStep / addTokens 的版本推进冲突。
     * 已经是终态的 run 不重复收尾。
     */
    private void safeFinish(long runId, RunStatus status, String error, String finalAnswer) {
        runRepository.findById(runId).ifPresent(run -> {
            if (run.status() == RunStatus.RUNNING) {
                runRepository.finish(runId, status, run.version(), error, finalAnswer);
            }
        });
    }

    /** 请求级幂等重放：直接返回首次 run 的状态与持久化的最终回答，不再执行任何工具。 */
    private AgentRunResult replay(AgentRun run) {
        String answer = run.finalAnswer() != null
                ? run.finalAnswer()
                : "（该请求已受理，当前状态：" + run.status() + "）";
        return new AgentRunResult(run.id(), run.runNo(), run.status(), answer);
    }

    private String normalizeRequestKey(String requestKey) {
        if (requestKey == null || requestKey.isBlank()) {
            return null;
        }
        String key = requestKey.trim();
        if (key.length() > 128) {
            throw new IllegalArgumentException("Idempotency-Key too long (max 128 chars)");
        }
        return key;
    }

    private String generateRunNo() {
        return "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
    }

    /** 对外返回的最小结果。 */
    public record AgentRunResult(long runId, String runNo, RunStatus status, String answer) {
    }
}
