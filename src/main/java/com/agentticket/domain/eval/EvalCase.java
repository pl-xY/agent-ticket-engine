package com.agentticket.domain.eval;

/**
 * 一条评测用例。
 *
 * @param id               用例 id
 * @param category         knowledge / query / create / finish
 * @param message          用户输入
 * @param expectedTool     期望调用的工具；finish 类为 null
 * @param expectedIntent   期望意图
 * @param knowledgeKeyword 知识库评测时，命中的结果里应包含的关键词
 * @param note             用例说明
 */
public record EvalCase(
        String id,
        String category,
        String message,
        String expectedTool,
        String expectedIntent,
        String knowledgeKeyword,
        String note
) {
}