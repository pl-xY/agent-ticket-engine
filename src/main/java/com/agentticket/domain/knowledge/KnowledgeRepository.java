package com.agentticket.domain.knowledge;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 知识库持久化。
 *
 * <p>两个幂等点：
 * <ul>
 *   <li>{@code knowledge_doc.content_hash} 唯一：同一篇文档不会重复入库；</li>
 *   <li>{@code knowledge_chunk(doc_id, chunk_no)} 唯一 + upsert：重复索引不会产生重复 chunk。</li>
 * </ul>
 */
@Repository
public class KnowledgeRepository {

    private final JdbcTemplate jdbc;

    public KnowledgeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<KnowledgeDoc> DOC_MAPPER = (rs, i) -> new KnowledgeDoc(
            rs.getLong("id"),
            rs.getString("title"),
            rs.getString("source_type"),
            rs.getString("source_uri"),
            rs.getString("content_hash"),
            rs.getString("status"),
            rs.getInt("chunk_count"),
            (Long) rs.getObject("created_by", Long.class),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
    );

    private static final RowMapper<KnowledgeChunk> CHUNK_MAPPER = (rs, i) -> new KnowledgeChunk(
            rs.getLong("id"),
            rs.getLong("doc_id"),
            rs.getInt("chunk_no"),
            rs.getString("content"),
            rs.getString("doc_title"),
            rs.getObject("similarity", Double.class)
    );

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    public Optional<KnowledgeDoc> findDocByHash(String contentHash) {
        return jdbc.query("SELECT * FROM knowledge_doc WHERE content_hash = ?", DOC_MAPPER, contentHash)
                .stream().findFirst();
    }

    public Optional<KnowledgeDoc> findDocById(long id) {
        return jdbc.query("SELECT * FROM knowledge_doc WHERE id = ?", DOC_MAPPER, id)
                .stream().findFirst();
    }

    /** 幂等创建文档：冲突时返回已有 id。 */
    public long insertDocIfAbsent(String title, String sourceType, String sourceUri,
                                  String contentHash, Long createdBy) {
        List<Long> ids = jdbc.query(
                """
                INSERT INTO knowledge_doc (title, source_type, source_uri, content_hash,
                                           status, created_by)
                VALUES (?, ?, ?, ?, 'INDEXING', ?)
                ON CONFLICT (content_hash) DO NOTHING
                RETURNING id
                """,
                (rs, i) -> rs.getLong("id"),
                title, sourceType, sourceUri, contentHash, createdBy);

        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        return findDocByHash(contentHash)
                .orElseThrow(() -> new IllegalStateException(
                        "Content hash conflict but doc not found: " + contentHash))
                .id();
    }

    /** 幂等写入 chunk：同一 (doc_id, chunk_no) 覆盖旧内容。 */
    public void upsertChunk(long docId, int chunkNo, String content, float[] embedding) {
        jdbc.update(
                """
                INSERT INTO knowledge_chunk (doc_id, chunk_no, content, embedding)
                VALUES (?, ?, ?, CAST(? AS vector))
                ON CONFLICT (doc_id, chunk_no) DO UPDATE
                SET content = EXCLUDED.content,
                    embedding = EXCLUDED.embedding
                """,
                docId, chunkNo, content, toVectorLiteral(embedding));
    }

    public void updateDocStatus(long docId, String status, int chunkCount) {
        jdbc.update(
                """
                UPDATE knowledge_doc
                SET status = ?, chunk_count = ?, updated_at = now()
                WHERE id = ?
                """,
                status, chunkCount, docId);
    }

    public List<KnowledgeDoc> findAllDocs() {
        return jdbc.query("SELECT * FROM knowledge_doc ORDER BY created_at DESC LIMIT 100", DOC_MAPPER);
    }

    /**
     * 向量检索：pgvector 余弦距离 {@code <=>}，similarity = 1 - distance。
     */
    public List<KnowledgeChunk> search(float[] queryVector, int limit) {
        String literal = toVectorLiteral(queryVector);
        return jdbc.query(
                """
                SELECT c.id, c.doc_id, c.chunk_no, c.content,
                       d.title AS doc_title,
                       1 - (c.embedding <=> CAST(? AS vector)) AS similarity
                FROM knowledge_chunk c
                JOIN knowledge_doc d ON d.id = c.doc_id
                WHERE c.embedding IS NOT NULL
                ORDER BY c.embedding <=> CAST(? AS vector)
                LIMIT ?
                """,
                CHUNK_MAPPER, literal, literal, limit);
    }

    /** 把 float[] 转成 pgvector 的 '[0.1,0.2,...]' 字面量。 */
    static String toVectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 8);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}