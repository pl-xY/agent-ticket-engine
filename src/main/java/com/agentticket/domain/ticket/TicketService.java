package com.agentticket.domain.ticket;

import com.agentticket.common.enums.TicketAction;
import com.agentticket.common.enums.TicketStatus;
import com.agentticket.common.exception.IllegalStateTransitionException;
import com.agentticket.common.security.CurrentUser;
import com.agentticket.common.security.CurrentUserContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;

/**
 * 工单业务服务。
 *
 * <p>两条硬规则：
 * <ol>
 *   <li>任何状态变更只能通过 {@link TicketStateMachine}；</li>
 *   <li>任何写操作都必须同时写 ticket_log，业务过程可追溯。</li>
 * </ol>
 */
@Service
public class TicketService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private final TicketRepository ticketRepository;
    private final JdbcTemplate jdbc;

    public TicketService(TicketRepository ticketRepository, JdbcTemplate jdbc) {
        this.ticketRepository = ticketRepository;
        this.jdbc = jdbc;
    }

    /**
     * 建单：幂等。返回已有工单或新建工单。
     */
    @Transactional
    public Ticket create(TicketRepository.CreateTicketCommand cmd) {
        String ticketNo = (cmd.ticketNo() == null || cmd.ticketNo().isBlank())
                ? generateTicketNo()
                : cmd.ticketNo();

        TicketRepository.CreateTicketCommand normalized = new TicketRepository.CreateTicketCommand(
                ticketNo, cmd.title(), cmd.description(), cmd.category(),
                cmd.priority(), cmd.createdBy(), cmd.assigneeId(),
                cmd.idempotencyKey(), cmd.agentRunId());

        TicketRepository.InsertOutcome outcome = ticketRepository.insertIfAbsent(normalized);
        Ticket ticket = ticketRepository.findById(outcome.id())
                .orElseThrow(() -> new IllegalStateException("Ticket missing after insert: " + outcome.id()));

        if (outcome.created()) {
            writeLog(ticket.id(), null, TicketStatus.PENDING, TicketAction.CREATE,
                    cmd.createdBy(), cmd.agentRunId() != null ? "AGENT" : "USER", "ticket created");
        }
        return ticket;
    }

    public List<Ticket> getMine(TicketStatus status) {
        CurrentUser user = CurrentUserContext.require();
        return ticketRepository.findByCreatedBy(user.id(), status);
    }

    /**
     * 推进工单状态。并发冲突时抛 409，让调用方重读后重试，绝不静默覆盖。
     */
    @Transactional
    public Ticket transit(long ticketId, TicketAction action) {
        CurrentUser user = CurrentUserContext.require();
        Ticket current = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new NoSuchElementException("Ticket not found: " + ticketId));

        boolean owner = Objects.equals(current.createdBy(), user.id());
        if (!owner && !user.isSupport()) {
            throw new IllegalStateException("No permission to modify ticket " + ticketId);
        }

        TicketStatus to = TicketStateMachine.transit(current.status(), action);
        Long assignee = action == TicketAction.ASSIGN ? user.id() : current.assigneeId();

        int updated = ticketRepository.updateStatus(ticketId, current.version(), to, assignee);
        if (updated == 0) {
            throw new IllegalStateTransitionException(
                    current.status().name(), action.name(),
                    "Concurrent modification detected, please retry");
        }

        writeLog(ticketId, current.status(), to, action, user.id(), "USER", null);
        return ticketRepository.findById(ticketId).orElseThrow();
    }

    private void writeLog(long ticketId, TicketStatus from, TicketStatus to, TicketAction action,
                          Long operatorId, String operatorType, String remark) {
        jdbc.update(
                """
                INSERT INTO ticket_log (ticket_id, from_status, to_status, action,
                                        operator_id, operator_type, remark)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                ticketId,
                from == null ? null : from.name(),
                to.name(),
                action.name(),
                operatorId,
                operatorType,
                remark);
    }

    private String generateTicketNo() {
        String random = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return "T" + LocalDate.now().format(DAY) + "-" + random;
    }
}