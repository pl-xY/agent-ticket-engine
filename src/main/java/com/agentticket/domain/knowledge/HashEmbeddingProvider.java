package com.agentticket.domain.knowledge;

/**
 * 本地降级向量化：字符 2-gram 哈希 + 归一化。
 *
 * <p>它不是语义 embedding，检索效果有限，但有两个重要用途：
 * <ul>
 *   <li>没有 API key 时，入库/检索全链路仍然能跑通、能测试；</li>
 *   <li>生产环境切换成真实 embedding 时，业务代码和数据库结构完全不变。</li>
 * </ul>
 *
 * <p>面试时主动说明这是"降级实现"，比假装它是语义检索更可信。
 */
public class HashEmbeddingProvider implements EmbeddingProvider {

    private final int dimensions;

    public HashEmbeddingProvider(int dimensions) {
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        this.dimensions = dimensions;
    }

    @Override
    public float[] embed(String text) {
        float[] vector = new float[dimensions];
        if (text == null || text.isBlank()) {
            vector[0] = 1f;
            return vector;
        }

        String normalized = text.toLowerCase().replaceAll("\\s+", "");

        // 字符 2-gram：对中文比按空格分词更稳定
        for (int i = 0; i + 1 < normalized.length(); i++) {
            String gram = normalized.substring(i, i + 2);
            int index = Math.floorMod(gram.hashCode(), dimensions);
            vector[index] += 1f;
        }

        // 单字兜底，提升短查询的命中率
        for (int i = 0; i < normalized.length(); i++) {
            int index = Math.floorMod(
                    String.valueOf(normalized.charAt(i)).hashCode(), dimensions);
            vector[index] += 0.5f;
        }

        normalize(vector);
        return vector;
    }

    private void normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        double norm = Math.sqrt(sum);
        if (norm == 0) {
            vector[0] = 1f;
            return;
        }
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / norm);
        }
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}