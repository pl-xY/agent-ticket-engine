package com.agentticket.domain.agent;

import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.exception.ActiveRunLimitException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Agent run 持久化。
 *
 * <p>所有状态推进都带版本条件（乐观锁），返回 0 行表示并发冲突。
 * 恢复扫描必须依赖 {@link #acquireForRecovery}，否则两个实例会同时恢复同一个 run，
 * 导致同一个 Tool 被并发重试。
 */
@Repository
public class AgentRunRepository {

    private final JdbcTemplate jdbc;

    private final AgentProperties properties;

    public AgentRunRepository(JdbcTemplate jdbc, AgentProperties properties) {
        this.properties = properties;
        this.jdbc = jdbc;
    }

    private static final RowMapper<AgentRun> MAPPER = (rs, i) -> new AgentRun(
            rs.getLong("id"),
            rs.getString("run_no"),
            rs.getLong("user_id"),
            rs.getString("session_id"),
            rs.getString("user_message"),
            RunStatus.valueOf(rs.getString("status")),
            rs.getString("intent"),
            rs.getInt("current_step"),
            rs.getInt("total_tokens"),
            rs.getInt("token_budget"),
            toInstant(rs.getTimestamp("deadline")),
            rs.getString("request_key"),
            rs.getString("final_answer"),
            rs.getInt("version"),
            rs.getString("error_message"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("finished_at"))
    );

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    // 同一用户的准入串行化。锁仅持有到插入提交，模型与工具不在事务内。
    @Transactional
    public long create(String runNo, long userId, String sessionId, String userMessage,
                       int tokenBudget, Instant deadline, String requestKey) {
        jdbc.queryForObject("SELECT id FROM sys_user WHERE id = ? FOR UPDATE", Long.class, userId);
        if (countActiveByUser(userId) >= properties.maxActiveRunsPerUser()) {
            throw new ActiveRunLimitException("Too many active runs for user " + userId
                    + " (limit " + properties.maxActiveRunsPerUser() + ")");
        }
        List<Long> ids = jdbc.query(
                """
                INSERT INTO agent_run (run_no, user_id, session_id, user_message,
                                       status, token_budget, deadline, request_key)
                VALUES (?, ?, ?, ?, 'PENDING', ?, ?, ?)
                RETURNING id
                """,
                (rs, i) -> rs.getLong("id"),
                runNo, userId, sessionId, userMessage, tokenBudget,
                deadline == null ? null : Timestamp.from(deadline), requestKey);
        return ids.get(0);
    }

    public Optional<AgentRun> findById(long id) {
        return jdbc.query("SELECT * FROM agent_run WHERE id = ?", MAPPER, id)
                .stream().findFirst();
    }

    public Optional<AgentRun> findByRunNo(String runNo) {
        return jdbc.query("SELECT * FROM agent_run WHERE run_no = ?", MAPPER, runNo)
                .stream().findFirst();
    }

    /** 请求级幂等：按 (user_id, request_key) 反查已受理的 run。 */
    public Optional<AgentRun> findByUserAndRequestKey(long userId, String requestKey) {
        return jdbc.query(
                "SELECT * FROM agent_run WHERE user_id = ? AND request_key = ?",
                MAPPER, userId, requestKey)
                .stream().findFirst();
    }

    /** 单用户进行中的 run 数（PENDING / RUNNING）。WAITING_APPROVAL 等待人工处理，不占用名额。 */
    public int countActiveByUser(long userId) {
        Integer count = jdbc.queryForObject(
                """
                SELECT count(*) FROM agent_run
                WHERE user_id = ? AND status IN ('PENDING', 'RUNNING')
                """,
                Integer.class, userId);
        return count == null ? 0 : count;
    }

    /** PENDING -> RUNNING。返回 0 表示已被其他线程启动。 */
    public int start(long id, int expectedVersion) {
        return jdbc.update(
                """
                UPDATE agent_run
                SET status = 'RUNNING', started_at = now(), version = version + 1
                WHERE id = ? AND status = 'PENDING' AND version = ?
                """,
                id, expectedVersion);
    }

    public int advanceStep(long id, int stepNo) {
        return jdbc.update(
                """
                UPDATE agent_run
                SET current_step = GREATEST(current_step, ?), version = version + 1
                WHERE id = ? AND status = 'RUNNING'
                """,
                stepNo, id);
    }

    /** 终态推进。必须带版本，防止重复收尾。finalAnswer 仅成功终态写入，用于幂等重放。 */
    public int finish(long id, RunStatus status, int expectedVersion, String errorMessage,
                      String finalAnswer) {
        return jdbc.update(
                """
                UPDATE agent_run
                SET status = ?, error_message = ?, final_answer = ?,
                    finished_at = now(), version = version + 1
                WHERE id = ? AND version = ? AND status = 'RUNNING'
                """,
                status.name(), errorMessage, finalAnswer, id, expectedVersion);
    }

    public int addTokens(long id, int tokens) {
        return jdbc.update(
                "UPDATE agent_run SET total_tokens = total_tokens + ? WHERE id = ?",
                tokens, id);
    }

    /**
     * 恢复前的"接管"：只递增版本，不改状态。
     * 两个实例同时对同一个 run 调用，只有一个是 1，另一个是 0。
     */
    public int acquireForRecovery(long id, int expectedVersion) {
        return jdbc.update(
                """
                UPDATE agent_run
                SET version = version + 1
                WHERE id = ? AND status = 'RUNNING' AND version = ?
                """,
                id, expectedVersion);
    }

    public List<AgentRun> findRunning() {
        return jdbc.query(
                """
                SELECT * FROM agent_run
                WHERE status = 'RUNNING'
                ORDER BY created_at
                LIMIT 100
                """,
                MAPPER);
    }

    /**
     * 恢复扫描：找出"最近没有任何进展"且仍为 RUNNING 的 run。
     *
     * <p>判定依据是 created_at 与最近一个 step 的 started_at 的较大值，
     * 而不是只看 created_at：否则一个创建很久但仍在持续推进的 run 会被误接管，
     * 与正在执行它的实例并发修改同一个 run。
     */
    public List<AgentRun> findStaleRunning(Instant olderThan) {
        return jdbc.query(
                """
                SELECT r.* FROM agent_run r
                WHERE r.status = 'RUNNING'
                  AND GREATEST(
                        r.created_at,
                        COALESCE((SELECT max(s.started_at) FROM agent_step s
                                  WHERE s.run_id = r.id), r.created_at)
                      ) < ?
                ORDER BY r.created_at
                LIMIT 100
                """,
                MAPPER, Timestamp.from(olderThan));
    }
}
