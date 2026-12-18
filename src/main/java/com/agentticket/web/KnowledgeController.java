package com.agentticket.web;

import com.agentticket.common.security.CurrentUserContext;
import com.agentticket.domain.knowledge.KnowledgeChunk;
import com.agentticket.domain.knowledge.KnowledgeDoc;
import com.agentticket.domain.knowledge.KnowledgeService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库接口：入库、列表、检索。
 *
 * <p>入库接口需要登录身份（用于 created_by），检索和列表也走身份拦截器，
 * 保持和工单接口一致的权限边界。
 */
@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeService knowledgeService;

    public KnowledgeController(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    public record IngestRequest(
            String title,
            String content,
            String sourceType,
            String sourceUri
    ) {
    }

    public record SearchRequest(String query, Integer topK) {
    }

    @PostMapping("/docs")
    public Map<String, Object> ingest(@RequestBody IngestRequest request) {
        if (request.content() == null || request.content().isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        var user = CurrentUserContext.require();
        KnowledgeService.IngestResult result = knowledgeService.ingest(
                request.title(), request.content(), request.sourceType(),
                request.sourceUri(), user.id());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("doc", result.doc());
        body.put("created", result.created());
        return body;
    }

    @GetMapping("/docs")
    public List<KnowledgeDoc> docs() {
        return knowledgeService.listDocs();
    }

    @PostMapping("/search")
    public Map<String, Object> search(@RequestBody SearchRequest request) {
        int topK = request.topK() == null ? 3 : request.topK();
        List<KnowledgeChunk> chunks = knowledgeService.search(request.query(), topK);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", request.query());
        body.put("count", chunks.size());
        body.put("chunks", chunks);
        return body;
    }
}