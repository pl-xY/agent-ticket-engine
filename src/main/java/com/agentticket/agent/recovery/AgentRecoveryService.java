package com.agentticket.agent.recovery;

import com.agentticket.agent.tool.Tool;
import com.agentticket.agent.tool.ToolContext;
import com.agentticket.agent.tool.ToolRegistry;
import com.agentticket.agent.tool.ToolResult;
import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.enums.StepType;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.UserLookup;
import com.agentticket.domain.agent.AgentExecutor;
import com.agentticket.domain.agent.AgentRun;
import com.agentticket.domain.agent.AgentRunRepository;
import com.agentticket.domain.agent.AgentStep;
import com.agentticket.domain.agent.AgentStepRepository;
import com.agentticket.domain.agent.StepRecoveryDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 恢复服务：把"停在半路"的 run 拉回可继续的状态。
 *
 * <p>核心不是"重跑"，而是"先判断副作用是否已经发生"：
 * <pre>
 * PENDING / FAILED  → 同一幂等键重试
 * RUNNING           → 按 Tool 声明的能力决定：
 *                       支持对账 → 用幂等键反查业务表
 *                         查到   = 副作用已发生 → 标记 SUCCEEDED，继续循环
 *                         查不到 → 只在期限内用原键重试，过期转人工
 *                       不支持对账但只读（safeToRetry）→ 同键重试
 *                       两者都不是 → 标记 UNKNOWN 转人工，禁止自动重试
 * UNKNOWN           → 转人工，禁止自动重试
 * </pre>
 *
 * <p>对账永远先于重试。这是整个项目最值得在面试里讲的一段逻辑。
 *
 * <p>本服务不依赖任何具体业务表：对账逻辑由各 Tool 的
 * {@link Tool#reconcile(String)} 提供，新增有副作用的工具只需实现该接口。
 */
@Service
public class AgentRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(AgentRecoveryService.class);

    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final ToolRegistry toolRegistry;
    private final AgentExecutor agentExecutor;
    private final UserLookup userLookup;

    public AgentRecoveryService(AgentRunRepository runRepository,
                                AgentStepRepository stepRepository,
                                ToolRegistry toolRegistry,
                                AgentExecutor agentExecutor,
                                UserLookup userLookup) {
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
        this.toolRegistry = toolRegistry;
        this.agentExecutor = agentExecutor;
        this.userLookup = userLookup;
    }

    /** 定时扫描入口：只处理超过阈值仍是 RUNNING 的 run。 */
    public RecoveryReport recoverStale(Instant olderThan) {
        List<AgentRun> runs = runRepository.findStaleRunning(olderThan);
        int resumed = 0;
        int skipped = 0;
        int manual = 0;

        for (AgentRun run : runs) {
            try {
                switch (recover(run.id())) {
                    case RESUMED -> resumed++;
                    case SKIPPED -> skipped++;
                    case MANUAL_INTERVENTION -> manual++;
                }
            } catch (RuntimeException e) {
                log.error("Recovery failed for run={}, will recheck later", run.id(), e);
                skipped++;
            }
        }
        return new RecoveryReport(runs.size(), resumed, skipped, manual);
    }

    /**
     * 恢复单个 run。幂等：重复调用不会重复执行已成功的工具。
     */
    public RecoveryOutcome recover(long runId) {
        AgentRun run = runRepository.findById(runId).orElse(null);
        if (run == null || !run.status().needsRecovery()) {
            return RecoveryOutcome.SKIPPED;
        }

        // 接管：只有一个实例能拿到，避免并发恢复同一个 run
        if (runRepository.acquireForRecovery(runId, run.version()) == 0) {
            return RecoveryOutcome.SKIPPED;
        }

        List<AgentStep> steps = stepRepository.findByRun(runId);
        Optional<AgentStep> pending = steps.stream()
                .filter(s -> s.stepType() == StepType.TOOL && !s.status().isTerminal())
                .reduce((a, b) -> b);

        if (pending.isPresent()) {
            AgentStep step = pending.get();
            StepRecoveryDecision decision = StepRecoveryDecision.decide(step.status());
            log.info("Recovering run={} step={} status={} decision={}",
                    runId, step.stepNo(), step.status(), decision);

            RecoveryOutcome outcome = switch (decision) {
                case RECONCILE -> reconcile(run, step);
                case RETRY_SAFE -> retry(run, step);
                case MANUAL_INTERVENTION -> RecoveryOutcome.MANUAL_INTERVENTION;
                case REUSE_RESULT, SKIP -> RecoveryOutcome.RESUMED;
            };
            if (outcome == RecoveryOutcome.MANUAL_INTERVENTION) {
                markWaitingApproval(runId, step);
            }
            if (outcome != RecoveryOutcome.RESUMED) return outcome;
        }
        // 未完成的 TOOL 已处理，继续把循环跑完
        AgentRun latest = runRepository.findById(runId).orElseThrow();
        if (latest.status() != RunStatus.RUNNING) {
            return RecoveryOutcome.SKIPPED;
        }

        agentExecutor.resume(runId);
        return RecoveryOutcome.RESUMED;
    }

    /**
     * RUNNING 的对账。
     *
     * <p>先看 Tool 声明的恢复能力，而不是直接查某张业务表：
     * <ul>
     *   <li>支持对账：调用 {@link Tool#reconcile(String)}，
     *       查到 → 回填 observation 并标记 SUCCEEDED；
     *       查不到 → 用<b>同一个幂等键</b>立即重试；</li>
     *   <li>只读工具（safeToRetry）：无副作用，直接同键重试；</li>
     *   <li>两者都不是：无法确认副作用，标记 UNKNOWN 转人工。</li>
     * </ul>
     */
    private RecoveryOutcome reconcile(AgentRun run, AgentStep step) {
        if (step.idempotencyKey() == null || step.idempotencyKey().isBlank()) {
            stepRepository.markUnknown(step.id(), "RUNNING tool without idempotency key");
            return RecoveryOutcome.MANUAL_INTERVENTION;
        }
        if (step.actionName() == null || !toolRegistry.contains(step.actionName())) {
            stepRepository.markUnknown(step.id(), "tool no longer registered: " + step.actionName());
            return RecoveryOutcome.MANUAL_INTERVENTION;
        }

        Tool tool = toolRegistry.get(step.actionName());

        if (tool.supportsReconciliation()) {
            Optional<Map<String, Object>> found = tool.reconcile(step.idempotencyKey());
            if (found.isPresent()) {
                if (stepRepository.markSucceeded(step.id(), found.get(), null) == 0) {
                    return RecoveryOutcome.SKIPPED;
                }
                log.info("Reconciled run={} step={}: side effect already exists, tool={}",
                        run.id(), step.stepNo(), tool.name());
                return RecoveryOutcome.RESUMED;
            }
            if (run.deadline() != null && !Instant.now().isBefore(run.deadline())) {
                stepRepository.markUnknown(step.id(), "Run expired, retry suppressed");
                return RecoveryOutcome.MANUAL_INTERVENTION;
            }
            // 没有副作用：先标 FAILED 让 resetToRunning 能接管，再复用同一幂等键重试
            stepRepository.markFailed(step.id(),
                    "reconcile: no business side effect found, retry with same key", null);
            log.info("Reconciled run={} step={}: no side effect, retrying with key {}",
                    run.id(), step.stepNo(), step.idempotencyKey());
            return retry(run, step);
        }

        if (tool.safeToRetry()) {
            stepRepository.markFailed(step.id(),
                    "reconcile: read-only tool, retry with same key", null);
            log.info("Reconciled run={} step={}: read-only tool {}, retrying",
                    run.id(), step.stepNo(), tool.name());
            return retry(run, step);
        }

        stepRepository.markUnknown(step.id(),
                "tool does not support reconciliation: " + tool.name());
        log.warn("Run={} step={} tool={} cannot be reconciled, escalating to manual intervention",
                run.id(), step.stepNo(), tool.name());
        return RecoveryOutcome.MANUAL_INTERVENTION;
    }

    /**
     * FAILED / PENDING 的重试：复用同一个幂等键。
     */
    private RecoveryOutcome retry(AgentRun run, AgentStep step) {
        if (step.actionName() == null || !toolRegistry.contains(step.actionName())) {
            stepRepository.markUnknown(step.id(), "tool no longer registered: " + step.actionName());
            return RecoveryOutcome.MANUAL_INTERVENTION;
        }
        CurrentUser user = userLookup.require(run.userId());
        Tool tool = toolRegistry.get(step.actionName());

        if (stepRepository.resetToRunning(step.id()) == 0) {
            log.warn("Retry skipped, step state changed: run={} step={}", run.id(), step.stepNo());
            return RecoveryOutcome.SKIPPED;
        }

        long startedAt = System.currentTimeMillis();
        try {
            ToolResult result = agentExecutor.executeTool(tool,
                    new ToolContext(run.id(), step.stepNo(), user, step.idempotencyKey()),
                    step.actionArgs(), run.deadline());

            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("success", result.success());
            observation.put("data", result.data());
            observation.put("message", result.message());
            observation.put("retried", true);
            int updated = stepRepository.markSucceeded(step.id(), observation,
                    (int) (System.currentTimeMillis() - startedAt));
            return updated == 1 ? RecoveryOutcome.RESUMED : RecoveryOutcome.SKIPPED;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            stepRepository.markUnknown(step.id(), "Retry result unknown: " + e.getMessage());
            return RecoveryOutcome.MANUAL_INTERVENTION;
        }
    }

    /** UNKNOWN：无法确认副作用，挂起等人工，绝不自动重试。 */
    private void markWaitingApproval(long runId, AgentStep step) {
        runRepository.findById(runId).ifPresent(run ->
                runRepository.finish(runId, RunStatus.WAITING_APPROVAL, run.version(),
                        "Manual intervention required for step " + step.stepNo(), null));
    }

    public enum RecoveryOutcome {
        RESUMED,
        SKIPPED,
        MANUAL_INTERVENTION
    }

    public record RecoveryReport(int scanned, int resumed, int skipped, int manual) {
    }
}
