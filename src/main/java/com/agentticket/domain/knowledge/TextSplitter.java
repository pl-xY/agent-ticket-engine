package com.agentticket.domain.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * 极简文本切分器。
 *
 * <p>策略：
 * <ol>
 *   <li>先按空行分段，保留段落完整性；</li>
 *   <li>段落超过 maxChars 时再按字符硬切，带 overlap 防止语义被切断；</li>
 *   <li>小段合并到接近 maxChars，减少碎片。</li>
 * </ol>
 *
 * <p>为什么不做语义切分：这个项目的知识库规模很小，切分策略不是差异化点。
 * 把复杂度留给"入库幂等"和"检索可解释"更划算。
 */
public final class TextSplitter {

    private TextSplitter() {
    }

    public static List<String> split(String text, int maxChars, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int limit = maxChars <= 0 ? 500 : maxChars;
        int safeOverlap = Math.max(0, Math.min(overlap, limit / 4));

        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        String[] paragraphs = normalized.split("\n\\s*\n");

        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        for (String raw : paragraphs) {
            String paragraph = raw.trim();
            if (paragraph.isEmpty()) {
                continue;
            }

            if (paragraph.length() > limit) {
                flush(current, chunks);
                chunks.addAll(splitLong(paragraph, limit, safeOverlap));
                continue;
            }

            if (current.length() + paragraph.length() + 1 > limit) {
                flush(current, chunks);
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(paragraph);
        }

        flush(current, chunks);
        return chunks;
    }

    private static void flush(StringBuilder current, List<String> chunks) {
        if (current.length() > 0) {
            chunks.add(current.toString());
            current.setLength(0);
        }
    }

    private static List<String> splitLong(String text, int maxChars, int overlap) {
        List<String> result = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + maxChars, text.length());
            String piece = text.substring(start, end).trim();
            if (!piece.isEmpty()) {
                result.add(piece);
            }
            if (end == text.length()) {
                break;
            }
            start = Math.max(end - overlap, start + 1);
        }
        return result;
    }
}