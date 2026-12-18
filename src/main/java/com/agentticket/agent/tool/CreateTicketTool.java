package com.agentticket.agent.tool;

import com.agentticket.domain.ticket.Ticket;
import com.agentticket.domain.ticket.TicketRepository;
import com.agentticket.domain.ticket.TicketService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 建单工具：会写数据库，是"副作用工具"。
 *
 * <p>幂等键来自 {@link ToolContext#idempotencyKey()}，由执行引擎在调用前落库，
 * 恢复时保持不变。模型无法覆盖这个 key。
 */
@Component
public class CreateTicketTool implements Tool {

    private final TicketService ticketService;
    private final TicketRepository ticketRepository;

    public CreateTicketTool(TicketService ticketService, TicketRepository ticketRepository) {
        this.ticketService = ticketService;
        this.ticketRepository = ticketRepository;
    }

    @Override
    public String name() {
        return "createTicket";
    }

    @Override
    public String description() {
        return "当用户明确描述了故障或需求、且知识库无法解决时，创建一张 IT 工单。"
                + "调用前必须已经获得标题和描述；信息不足时不要调用，先向用户追问。";
    }

    @Override
    public String parameterSchema() {
        return """
                {"type":"object","properties":{
                  "title":{"type":"string","description":"工单标题，尽量 20 字以内"},
                  "description":{"type":"string","description":"故障或需求的完整描述"},
                  "category":{"type":"string","enum":["NETWORK","HARDWARE","ACCOUNT","SOFTWARE","OTHER"]},
                  "priority":{"type":"integer","minimum":1,"maximum":5,"description":"1 最高，5 最低，默认 3"}
                },"required":["title","description"]}
                """;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String title = ToolArgs.string(args, "title");
        String description = ToolArgs.string(args, "description");
        if (title == null || title.isBlank()) {
            return ToolResult.fail("title is required");
        }
        if (description == null || description.isBlank()) {
            return ToolResult.fail("description is required");
        }

        String category = ToolArgs.string(args, "category", "OTHER").toUpperCase();
        short priority = ToolArgs.shortValue(args, "priority", (short) 3);

        Ticket ticket = ticketService.create(new TicketRepository.CreateTicketCommand(
                null,
                title,
                description,
                category,
                priority,
                context.user().id(),
                null,
                context.idempotencyKey(),
                context.runId()
        ));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ticketId", ticket.id());
        data.put("ticketNo", ticket.ticketNo());
        data.put("status", ticket.status().name());
        data.put("title", ticket.title());
        return ToolResult.ok(data, "ticket created");
    }

    @Override
    public boolean supportsReconciliation() {
        return true;
    }

    /**
     * 崩溃恢复对账：按幂等键反查 ticket 表。
     * 返回的 observation 与正常执行保持同一结构，便于模型在恢复后继续推理。
     */
    @Override
    public Optional<Map<String, Object>> reconcile(String idempotencyKey) {
        return ticketRepository.findByIdempotencyKey(idempotencyKey).map(ticket -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("ticketId", ticket.id());
            data.put("ticketNo", ticket.ticketNo());
            data.put("status", ticket.status().name());
            data.put("title", ticket.title());

            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("success", true);
            observation.put("reconciled", true);
            observation.put("data", data);
            observation.put("message", "ticket created");
            return observation;
        });
    }
}