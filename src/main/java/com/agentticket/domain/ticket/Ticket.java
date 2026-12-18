package com.agentticket.domain.ticket;

import com.agentticket.common.enums.TicketStatus;

import java.time.Instant;

/** 工单读模型。字段与 ticket 表一一对应。 */
public record Ticket(
        Long id,
        String ticketNo,
        String title,
        String description,
        String category,
        short priority,
        TicketStatus status,
        Long createdBy,
        Long assigneeId,
        String idempotencyKey,
        Long agentRunId,
        int version,
        Instant createdAt,
        Instant updatedAt
) {
}