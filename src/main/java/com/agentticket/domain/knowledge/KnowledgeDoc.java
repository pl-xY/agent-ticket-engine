package com.agentticket.domain.knowledge;

import java.time.Instant;

/** 知识文档读模型。 */
public record KnowledgeDoc(
        Long id,
        String title,
        String sourceType,
        String sourceUri,
        String contentHash,
        String status,
        int chunkCount,
        Long createdBy,
        Instant createdAt,
        Instant updatedAt
) {
}