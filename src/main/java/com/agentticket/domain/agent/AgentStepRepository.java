package com.agentticket.domain.agent;

import com.agentticket.common.enums.StepStatus;
import com.agentticket.common.enums.StepType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Agent step 持久化。
 *
 * <p>恢复协议的关键顺序在这里体现：
 * <ol>
 *   <li>调用 Tool 之前，先 {@code insertToolRunning} 把 status=RUNNING 和幂等键提交；</li>
 *   <li>Tool 执行完再 {@code markSucceeded}；</li>
 *   <li>崩溃后通过 {@code findByIdempotencyKey} 反查，判断副作用是否已经发生。</li>
 * </ol>
 */
@Repository
public class AgentStepRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AgentStepRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    private final RowMapper<AgentStep> MAPPER = (rs, i) -> new AgentStep(
            rs.getLong("id"),
            rs.getLong("run_id"),
            rs.getInt("step_no"),
            (Long) rs.getObject("parent_step_id", Long.class),
            StepType.valueOf(rs.getString("step_type")),
            rs.getString("decision_summary"),
            rs.getString("intent"),
            rs.getString("action_name"),
            readJson(rs.getString("action_args")),
            readJson(rs.getString("observation")),
            StepStatus.valueOf(rs.getString("status")),
            rs.getString("idempotency_key"),
            rs.getInt("attempt"),
            (Integer) rs.getObject("prompt_tokens", Integer.class),
            (Integer) rs.getObject("completion_tokens", Integer.class),
            (Integer) rs.getObject("latency_ms", Integer.class),
            rs.getString("error_message"),
            toInstant(rs.getTimestamp("started_at")),
            toInstant(rs.getTimestamp("finished_at"))
    );

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of("_raw", json);
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    /** DECISION 步骤：模型决策完成后立即落 SUCCEEDED。 */
    public long insertDecision(long runId, int stepNo, AgentDecision decision) {
        List<Long> ids = jdbc.query(
                """
                INSERT INTO agent_step (
                    run_id, step_no, step_type, decision_summary, intent,
                    action_name, action_args, status, started_at, finished_at
                ) VALUES (?, ?, 'DECISION', ?, ?, ?, CAST(? AS JSONB), 'SUCCEEDED', now(), now())
                RETURNING id
                """,
                (rs, i) -> rs.getLong("id"),
                runId, stepNo, decision.summary(), decision.intent(),
                decision.tool(), toJson(decision.args()));
        return ids.get(0);
    }

    /**
     * TOOL 步骤：执行前先落 RUNNING。调用方必须在这个方法返回后才真正执行 Tool。
     */
    public long insertToolRunning(long runId, int stepNo, Long parentStepId,
                                  String toolName, Map<String, Object> args,
                                  String idempotencyKey) {
        List<Long> ids = jdbc.query(
                """
                INSERT INTO agent_step (
                    run_id, step_no, parent_step_id, step_type, action_name,
                    action_args, status, idempotency_key, attempt, started_at
                ) VALUES (?, ?, ?, 'TOOL', ?, CAST(? AS JSONB), 'RUNNING', ?, 1, now())
                RETURNING id
                """,
                (rs, i) -> rs.getLong("id"),
                runId, stepNo, parentStepId, toolName,
                toJson(args), idempotencyKey);
        return ids.get(0);
    }

    public int markSucceeded(long stepId, Map<String, Object> observation, Integer latencyMs) {
        return jdbc.update(
                """
                UPDATE agent_step
                SET status = 'SUCCEEDED', observation = CAST(? AS JSONB),
                    latency_ms = ?, finished_at = now()
                WHERE id = ? AND status = 'RUNNING'
                """,
                toJson(observation), latencyMs, stepId);
    }

    public int markFailed(long stepId, String errorMessage, Integer latencyMs) {
        return jdbc.update(
                """
                UPDATE agent_step
                SET status = 'FAILED', error_message = ?, latency_ms = ?, finished_at = now()
                WHERE id = ? AND status IN ('RUNNING', 'PENDING')
                """,
                errorMessage, latencyMs, stepId);
    }

    public int markUnknown(long stepId, String reason) {
        return jdbc.update(
                """
                UPDATE agent_step
                SET status = 'UNKNOWN', error_message = ?, finished_at = now()
                WHERE id = ? AND status = 'RUNNING'
                """,
                reason, stepId);
    }

    /**
     * 重试前把 FAILED/PENDING 的 TOOL step 重置为 RUNNING。
     * 只允许这两类状态，避免把 SUCCEEDED/UNKNOWN 的步骤误重置。
     */
    public int resetToRunning(long stepId) {
        return jdbc.update(
                """
                UPDATE agent_step
                SET status = 'RUNNING', attempt = attempt + 1,
                    error_message = NULL, finished_at = NULL, started_at = now()
                WHERE id = ? AND status IN ('FAILED', 'PENDING')
                """,
                stepId);
    }

    public List<AgentStep> findByRun(long runId) {
        return jdbc.query(
                "SELECT * FROM agent_step WHERE run_id = ? ORDER BY step_no, id",
                MAPPER, runId);
    }

    public Optional<AgentStep> findById(long id) {
        return jdbc.query("SELECT * FROM agent_step WHERE id = ?", MAPPER, id)
                .stream().findFirst();
    }

    /** 恢复时使用：按幂等键查最后一次执行记录。 */
    public Optional<AgentStep> findByKey(String idempotencyKey) {
        return jdbc.query(
                "SELECT * FROM agent_step WHERE idempotency_key = ? ORDER BY id DESC LIMIT 1",
                MAPPER, idempotencyKey)
                .stream().findFirst();
    }

    private String toJson(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new IllegalArgumentException("Cannot serialize step payload", e);
        }
    }
}