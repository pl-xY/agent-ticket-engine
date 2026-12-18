package com.agentticket.domain.eval;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 知识库命中率评测：入库固定 fixture，再对 knowledge 类用例做检索。
 *
 * <p>阈值 0.7：这里故意使用 HashEmbeddingProvider 降级向量化，
 * 它不具备语义能力，能到 70% 已经说明切分和检索链路是通的。
 * 切换到真实 embedding 后应该上调阈值。
 */
@SpringBootTest(properties = {
        "app.recovery.enabled=false",
        "app.llm.api-key="
})
@Testcontainers(disabledWithoutDocker = true)
class KnowledgeEvalTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired
    private EvalService evalService;

    @Test
    void knowledgeHitRateShouldBeAtLeastSeventyPercent() {
        EvalReport report = evalService.runAll();

        assertThat(report.knowledgeTotal()).isGreaterThan(0);
        assertThat(report.knowledgeHitRate())
                .as("knowledge hit rate, detail: %s", report.knowledgeHits() + "/" + report.knowledgeTotal())
                .isGreaterThanOrEqualTo(0.7);
    }
}