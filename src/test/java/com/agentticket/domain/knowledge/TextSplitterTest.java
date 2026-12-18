package com.agentticket.domain.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TextSplitterTest {

    @Test
    void shouldReturnEmptyForBlankInput() {
        assertThat(TextSplitter.split(null, 100, 10)).isEmpty();
        assertThat(TextSplitter.split("   ", 100, 10)).isEmpty();
    }

    @Test
    void shouldMergeShortParagraphsIntoOneChunk() {
        List<String> chunks = TextSplitter.split("第一段内容\n\n第二段内容", 100, 10);
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0)).contains("第一段内容", "第二段内容");
    }

    @Test
    void shouldSplitLongParagraphWithOverlap() {
        String text = "a".repeat(250);
        List<String> chunks = TextSplitter.split(text, 100, 20);

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allMatch(c -> c.length() <= 100);
    }

    @Test
    void shouldNeverReturnBlankChunks() {
        List<String> chunks = TextSplitter.split("段落一\n\n\n\n段落二\n\n   \n段落三", 50, 5);
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allMatch(c -> !c.isBlank());
    }
}