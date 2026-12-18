package com.agentticket.agent.tool;

import com.agentticket.common.enums.TicketStatus;
import com.agentticket.domain.ticket.Ticket;
import com.agentticket.domain.ticket.TicketService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 查询本人工单工具（只读）。
 *
 * <p>注意：userId 只能来自 {@link ToolContext#user()}，绝不从 args 读取。
 * 这是"模型不能越权"的关键实现点。
 */
@Component
public class GetMyTicketsTool implements Tool {

    private final TicketService ticketService;

    public GetMyTicketsTool(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    @Override
    public String name() {
        return "getMyTickets";
    }

    @Override
    public String description() {
        return "查询当前登录用户自己的工单。只能返回当前用户创建的工单，不能查询其他人。";
    }

    @Override
    public String parameterSchema() {
        return """
                {"type":"object","properties":{
                  "status":{"type":"string","enum":["PENDING","PROCESSING","RESOLVED","CLOSED"],
                            "description":"可选，按状态过滤"}
                },"required":[]}
                """;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        TicketStatus status = ToolArgs.ticketStatus(args, "status");
        List<Ticket> tickets = ticketService.getMine(status);
        return ToolResult.ok(Map.of(
                "count", tickets.size(),
                "tickets", tickets
        ));
    }

    /** 只读工具：不产生副作用，恢复时可以直接重试。 */
    @Override
    public boolean safeToRetry() {
        return true;
    }
}