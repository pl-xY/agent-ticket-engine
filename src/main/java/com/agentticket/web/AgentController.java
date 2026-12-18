package com.agentticket.web;

import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.domain.agent.AgentExecutor;
import com.agentticket.domain.agent.AgentRun;
import com.agentticket.domain.agent.AgentRunRepository;
import com.agentticket.domain.agent.AgentStep;
import com.agentticket.domain.agent.AgentStepRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Agent 入口。
 *
 * <p>注意返回里包含 runId 和 runNo：用户和面试官都可以用 runNo 回看整条执行链，
 * 这是"可追溯"的对外体现。
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentExecutor agentExecutor;
    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;

    public AgentController(AgentExecutor agentExecutor,
                           AgentRunRepository runRepository,
                           AgentStepRepository stepRepository) {
        this.agentExecutor = agentExecutor;
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
    }

    public record ChatRequest(String message, String sessionId) {
    }

    public record ChatResponse(long runId, String runNo, String status, String answer) {
    }

    /**
     * 发起一次 Agent 执行。
     *
     * <p>支持请求级幂等：携带 {@code Idempotency-Key} 时，同一用户重复提交同一 key
     * 不会创建新 run，而是直接返回首次 run 的结果（含持久化的最终回答）。
     */
    @PostMapping("/runs")
    public ChatResponse chat(@RequestBody ChatRequest request,
                             @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        if (request.message() == null || request.message().isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
        AgentExecutor.AgentRunResult result = agentExecutor.execute(
                request.sessionId(), request.message(), idempotencyKey);
        return new ChatResponse(result.runId(), result.runNo(),
                result.status().name(), result.answer());
    }

    @GetMapping("/runs/{id}")
    public Map<String, Object> getRun(@PathVariable long id) {
        CurrentUser user = CurrentUserContext.require();
        AgentRun run = runRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Run not found: " + id));

        if (!Objects.equals(run.userId(), user.id()) && !user.isSupport()) {
            throw new IllegalStateException("No permission to view run " + id);
        }

        List<AgentStep> steps = stepRepository.findByRun(id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("run", run);
        body.put("steps", steps);
        return body;
    }
}