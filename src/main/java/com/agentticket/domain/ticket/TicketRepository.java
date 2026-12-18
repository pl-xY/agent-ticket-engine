package com.agentticket.domain.ticket;

import com.agentticket.common.enums.TicketStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * 工单持久化。
 *
 * <p>幂等的第一层在数据库：
 * {@code INSERT ... ON CONFLICT (idempotency_key) DO NOTHING RETURNING id}。
 * 冲突时返回空结果，再按 key 回查。这样即使 Redis 失效、Agent 重试，
 * 也不可能落下两条工单。
 */
@Repository
public class TicketRepository {

    private final JdbcTemplate jdbc;

    public TicketRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<Ticket> MAPPER = (rs, i) -> new Ticket(
            rs.getLong("id"),
            rs.getString("ticket_no"),
            rs.getString("title"),
            rs.getString("description"),
            rs.getString("category"),
            rs.getShort("priority"),
            TicketStatus.valueOf(rs.getString("status")),
            rs.getLong("created_by"),
            (Long) rs.getObject("assignee_id", Long.class),
            rs.getString("idempotency_key"),
            (Long) rs.getObject("agent_run_id", Long.class),
            rs.getInt("version"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
    );

    private static java.time.Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    public Optional<Ticket> findById(long id) {
        List<Ticket> rows = jdbc.query(
                "SELECT * FROM ticket WHERE id = ?", MAPPER, id);
        return rows.stream().findFirst();
    }

    public Optional<Ticket> findByIdempotencyKey(String key) {
        List<Ticket> rows = jdbc.query(
                "SELECT * FROM ticket WHERE idempotency_key = ?", MAPPER, key);
        return rows.stream().findFirst();
    }

    public List<Ticket> findByCreatedBy(Long userId, TicketStatus status) {
        if (status == null) {
            return jdbc.query(
                    "SELECT * FROM ticket WHERE created_by = ? ORDER BY created_at DESC LIMIT 50",
                    MAPPER, userId);
        }
        return jdbc.query(
                "SELECT * FROM ticket WHERE created_by = ? AND status = ? "
                        + "ORDER BY created_at DESC LIMIT 50",
                MAPPER, userId, status.name());
    }

    /**
     * 幂等插入。created=false 表示该幂等键已经存在，调用方应直接复用已有工单。
     */
    public InsertOutcome insertIfAbsent(CreateTicketCommand cmd) {
        List<Long> ids = jdbc.query(
                """
                INSERT INTO ticket (
                    ticket_no, title, description, category, priority, status,
                    created_by, assignee_id, idempotency_key, agent_run_id
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING id
                """,
                (rs, i) -> rs.getLong("id"),
                cmd.ticketNo(), cmd.title(), cmd.description(), cmd.category(),
                cmd.priority(), cmd.createdBy(), cmd.assigneeId(),
                cmd.idempotencyKey(), cmd.agentRunId());

        if (!ids.isEmpty()) {
            return new InsertOutcome(ids.get(0), true);
        }

        Ticket existing = findByIdempotencyKey(cmd.idempotencyKey())
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotency conflict but ticket not found: " + cmd.idempotencyKey()));
        return new InsertOutcome(existing.id(), false);
    }

    /**
     * 乐观锁更新状态。返回 0 表示版本冲突，调用方必须重新读取后再决定。
     */
    public int updateStatus(long id, int expectedVersion, TicketStatus to, Long assigneeId) {
        return jdbc.update(
                """
                UPDATE ticket
                SET status = ?,
                    assignee_id = COALESCE(CAST(? AS BIGINT), assignee_id),
                    resolved_at = CASE WHEN ? = 'RESOLVED' THEN now() ELSE resolved_at END,
                    version = version + 1,
                    updated_at = now()
                WHERE id = ? AND version = ?
                """,
                to.name(), assigneeId, to.name(), id, expectedVersion);
    }

    /** 插入结果：created 用来决定是否要补写 ticket_log。 */
    public record InsertOutcome(long id, boolean created) {
    }

    /** 建单命令。ticketNo 允许为空，由 Service 生成。 */
    public record CreateTicketCommand(
            String ticketNo,
            String title,
            String description,
            String category,
            short priority,
            long createdBy,
            Long assigneeId,
            String idempotencyKey,
            Long agentRunId
    ) {
    }
}