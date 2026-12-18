package com.agentticket.domain.knowledge;

import dev.langchain4j.model.embedding.EmbeddingModel;

/**
 * 基于 LangChain4j 的真实向量化实现（OpenAI 兼容端点）。
 *
 * <p>只在配置了 API key 时启用。业务代码只依赖 {@link EmbeddingProvider}，
 * 切换供应商不需要改 KnowledgeService。
 */
public class OpenAiEmbeddingProvider implements EmbeddingProvider {

    private final EmbeddingModel embeddingModel;
    private final int dimensions;

    public OpenAiEmbeddingProvider(EmbeddingModel embeddingModel, int dimensions) {
        this.embeddingModel = embeddingModel;
        this.dimensions = dimensions;
    }

    @Override
    public float[] embed(String text) {
        return embeddingModel.embed(text).content().vector();
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}