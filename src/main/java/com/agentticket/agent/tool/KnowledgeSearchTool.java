package com.agentticket.agent.tool;

import com.agentticket.domain.knowledge.KnowledgeChunk;
import com.agentticket.domain.knowledge.KnowledgeService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库检索工具（只读）。
 *
 * <p>它和建单工具的区别：这里不产生任何副作用，失败也不会污染业务数据。
 * 因此它不需要幂等键，恢复时可以直接重试。
 */
@Component
public class KnowledgeSearchTool implements Tool {

    private final KnowledgeService knowledgeService;

    public KnowledgeSearchTool(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    @Override
    public String name() {
        return "knowledgeSearch";
    }

    @Override
    public String description() {
        return "在 IT 知识库中检索故障排查指引。当用户描述故障、询问怎么办、如何排查时，"
                + "应优先调用它；如果知识库无法解决，再考虑创建工单。";
    }

    @Override
    public String parameterSchema() {
        return """
                {"type":"object","properties":{
                  "query":{"type":"string","description":"用用户的原话或提炼后的故障描述作为检索词"},
                  "topK":{"type":"integer","minimum":1,"maximum":10,"description":"返回条数，默认 3"}
                },"required":["query"]}
                """;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String query = ToolArgs.string(args, "query");
        if (query == null || query.isBlank()) {
            query = ToolArgs.string(args, "keyword");
        }
        if (query == null || query.isBlank()) {
            return ToolResult.fail("query is required");
        }

        int topK = ToolArgs.integer(args, "topK", 3);
        List<KnowledgeChunk> chunks = knowledgeService.search(query, topK);

        List<Map<String, Object>> items = new ArrayList<>();
        for (KnowledgeChunk chunk : chunks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("docTitle", chunk.docTitle());
            item.put("chunkNo", chunk.chunkNo());
            item.put("content", chunk.content());
            item.put("similarity", chunk.similarity());
            items.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", query);
        data.put("count", items.size());
        data.put("chunks", items);
        return ToolResult.ok(data);
    }

    /** 只读工具：不产生副作用，恢复时可以直接重试。 */
    @Override
    public boolean safeToRetry() {
        return true;
    }
}