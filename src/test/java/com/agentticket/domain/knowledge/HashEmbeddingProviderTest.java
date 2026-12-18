package com.agentticket.domain.knowledge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class HashEmbeddingProviderTest {

    private final HashEmbeddingProvider provider = new HashEmbeddingProvider(1024);

    @Test
    void shouldReturnConfiguredDimensions() {
        assertThat(provider.dimensions()).isEqualTo(1024);
        assertThat(provider.embed("网络故障").length).isEqualTo(1024);
    }

    @Test
    void shouldBeDeterministic() {
        assertThat(provider.embed("无法连接公司内网"))
                .isEqualTo(provider.embed("无法连接公司内网"));
    }

    @Test
    void shouldProduceUnitVector() {
        float[] vector = provider.embed("abc");
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        assertThat(Math.sqrt(sum)).isCloseTo(1.0, within(1e-5));
    }

    @Test
    void similarTextShouldHaveHigherCosineSimilarity() {
        float[] base = provider.embed("无法连接公司内网");
        float[] related = provider.embed("无法连接公司内网怎么办");
        float[] unrelated = provider.embed("今天天气很好");

        assertThat(cosine(base, related)).isGreaterThan(cosine(base, unrelated));
    }

    private double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}