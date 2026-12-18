package com.agentticket.web;

import com.agentticket.common.enums.TicketAction;
import com.agentticket.common.enums.TicketStatus;
import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.domain.ticket.Ticket;
import com.agentticket.domain.ticket.TicketRepository;
import com.agentticket.domain.ticket.TicketService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 工单 REST 接口（不走 Agent，用于对照和调试）。
 */
@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    public record CreateTicketRequest(
            String title,
            String description,
            String category,
            Short priority
    ) {
    }

    public record TransitionRequest(String action) {
    }

    @PostMapping
    public Ticket create(@RequestBody CreateTicketRequest request,
                         @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        var user = CurrentUserContext.require();
        String key = (idempotencyKey == null || idempotencyKey.isBlank())
                ? "manual:" + UUID.randomUUID()
                : idempotencyKey;

        return ticketService.create(new TicketRepository.CreateTicketCommand(
                null,
                request.title(),
                request.description(),
                request.category() == null ? "OTHER" : request.category(),
                request.priority() == null ? (short) 3 : request.priority(),
                user.id(),
                null,
                key,
                null
        ));
    }

    @GetMapping("/mine")
    public List<Ticket> mine(@RequestParam(required = false) String status) {
        TicketStatus filter = null;
        if (status != null && !status.isBlank()) {
            filter = TicketStatus.valueOf(status.toUpperCase());
        }
        return ticketService.getMine(filter);
    }

    @PostMapping("/{id}/transitions")
    public Ticket transit(@PathVariable long id, @RequestBody TransitionRequest request) {
        return ticketService.transit(id, TicketAction.valueOf(request.action().toUpperCase()));
    }
}