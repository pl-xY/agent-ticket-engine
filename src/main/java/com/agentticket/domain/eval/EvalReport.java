package com.agentticket.domain.eval;

import java.util.List;

/**
 * 评测报告。
 *
 * <p>三类指标：
 * <ul>
 *   <li>工具选择准确率：预测的工具与期望完全一致；</li>
 *   <li>意图准确率：预测的 intent 与期望一致；</li>
 *   <li>知识库命中率：检索结果 topK 中包含期望关键词。</li>
 * </ul>
 * 恢复成功率不在这里计算：它需要真实的崩溃/恢复过程，放在
 * {@code RecoveryEvalTest} 里统计。
 */
public record EvalReport(
        int total,
        int toolCorrect,
        int intentCorrect,
        double toolAccuracy,
        double intentAccuracy,
        int knowledgeTotal,
        int knowledgeHits,
        double knowledgeHitRate,
        List<CaseResult> details
) {

    public record CaseResult(
            String id,
            String category,
            String message,
            String expectedTool,
            String actualTool,
            boolean toolOk,
            String expectedIntent,
            String actualIntent,
            boolean intentOk,
            String note
    ) {
    }
}