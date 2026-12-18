package com.agentticket.domain.knowledge;

/**
 * 检索结果里的知识片段。
 *
 * <p>similarity 是 1 - 余弦距离，范围大致 0~1，越高越相关。
 */
public record KnowledgeChunk(
        Long id,
        long docId,
        int chunkNo,
        String content,
        String docTitle,
        Double similarity
) {
}