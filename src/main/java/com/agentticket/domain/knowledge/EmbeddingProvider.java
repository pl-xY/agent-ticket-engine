package com.agentticket.domain.knowledge;

/**
 * 向量化抽象。
 *
 * <p>不直接依赖 LangChain4j 的 EmbeddingModel 接口，原因有二：
 * <ol>
 *   <li>本地没有 key 时需要一个零依赖的降级实现；</li>
 *   <li>业务代码只关心"文本 -> float[]"，不应该被具体 SDK 的 API 绑死。</li>
 * </ol>
 */
public interface EmbeddingProvider {

    float[] embed(String text);

    /** 向量维度，必须与 knowledge_chunk.embedding 的列定义一致。 */
    int dimensions();
}