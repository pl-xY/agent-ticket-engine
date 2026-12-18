package com.agentticket.domain.knowledge;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * 知识库服务：入库 + 检索。
 *
 * <p>入库流程：
 * <pre>
 * 内容 SHA-256 → 文档幂等创建 → 切分 → 逐块 embedding → upsert chunk → 标记 READY
 * </pre>
 *
 * <p>设计取舍：入库是同步的。知识库规模小，先不引入消息队列；
 * 等真正需要处理大文件时，再把"切分+embedding"移到异步任务，接口不变。
 */
@Service
public class KnowledgeService {

    /** 必须与 V1__init_schema.sql 的 vector(1024) 一致。 */
    private static final int VECTOR_DIMENSIONS = 1024;
    private static final int MAX_CHARS = 500;
    private static final int OVERLAP = 80;

    private final KnowledgeRepository repository;
    private final EmbeddingProvider embeddingProvider;

    public KnowledgeService(KnowledgeRepository repository, EmbeddingProvider embeddingProvider) {
        if (embeddingProvider.dimensions() != VECTOR_DIMENSIONS) {
            throw new IllegalStateException(
                    "Embedding dimension " + embeddingProvider.dimensions()
                            + " does not match knowledge_chunk.embedding vector("
                            + VECTOR_DIMENSIONS + "). Update schema or config together.");
        }
        this.repository = repository;
        this.embeddingProvider = embeddingProvider;
    }

    /**
     * 幂等入库：同一内容重复提交，不会重复写入文档和 chunk。
     */
    public IngestResult ingest(String title, String content, String sourceType,
                               String sourceUri, Long createdBy) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        String safeTitle = (title == null || title.isBlank()) ? "未命名文档" : title.trim();
        String hash = sha256(content);

        var existing = repository.findDocByHash(hash);
        if (existing.isPresent() && "READY".equals(existing.get().status())) {
            return new IngestResult(existing.get(), false);
        }

        long docId = repository.insertDocIfAbsent(
                safeTitle, sourceType == null ? "MANUAL" : sourceType, sourceUri, hash, createdBy);

        List<String> chunks = TextSplitter.split(content, MAX_CHARS, OVERLAP);
        for (int i = 0; i < chunks.size(); i++) {
            float[] vector = embeddingProvider.embed(chunks.get(i));
            repository.upsertChunk(docId, i, chunks.get(i), vector);
        }

        repository.updateDocStatus(docId, "READY", chunks.size());
        KnowledgeDoc doc = repository.findDocById(docId)
                .orElseThrow(() -> new IllegalStateException("Knowledge doc missing: " + docId));
        return new IngestResult(doc, true);
    }

    /** 检索：返回最相关的 topK 个 chunk。 */
    public List<KnowledgeChunk> search(String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(topK <= 0 ? 3 : topK, 10));
        float[] vector = embeddingProvider.embed(query);
        return repository.search(vector, limit);
    }

    public List<KnowledgeDoc> listDocs() {
        return repository.findAllDocs();
    }

    public KnowledgeDoc requireDoc(long id) {
        return repository.findDocById(id)
                .orElseThrow(() -> new NoSuchElementException("Knowledge doc not found: " + id));
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public record IngestResult(KnowledgeDoc doc, boolean created) {
    }
}