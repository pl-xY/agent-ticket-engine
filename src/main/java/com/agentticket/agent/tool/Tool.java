package com.agentticket.agent.tool;

import java.util.Map;
import java.util.Optional;

/**
 * Agent 可调用的业务工具。
 *
 * <p>设计约束：
 * <ul>
 *   <li>Tool 只依赖 {@link ToolContext}，身份、runId、幂等键都由执行引擎注入，
 *       模型只能提供业务参数；</li>
 *   <li>任何写操作必须在 Tool 内使用 {@link ToolContext#idempotencyKey()}；</li>
 *   <li>Tool 抛出异常表示执行失败，由执行引擎决定标记 FAILED 还是 UNKNOWN；</li>
 *   <li>有副作用的 Tool 必须实现 {@link #supportsReconciliation()} 与
 *       {@link #reconcile(String)}，恢复服务通过它按幂等键反查业务表，
 *       而不是把某个业务表硬编码进恢复流程。</li>
 * </ul>
 */
public interface Tool {

    /** 模型看到的工具名，必须全局唯一且稳定。 */
    String name();

    /** 给模型看的用途说明，写清楚"什么时候该用"，而不是"它做了什么"。 */
    String description();

    /** JSON Schema 字符串，用于构造模型的工具定义。 */
    String parameterSchema();

    ToolResult execute(ToolContext context, Map<String, Object> args);

    /**
     * 是否支持按幂等键对账。有副作用的工具应当返回 true 并实现 {@link #reconcile(String)}。
     */
    default boolean supportsReconciliation() {
        return false;
    }

    /**
     * 按幂等键反查业务表：查到说明副作用已经发生，返回与正常执行一致的 observation；
     * 返回 empty 表示未查到副作用。仅当 {@link #supportsReconciliation()} 为 true 时被调用。
     */
    default Optional<Map<String, Object>> reconcile(String idempotencyKey) {
        return Optional.empty();
    }

    /**
     * 是否可以不看副作用直接安全重试（只读工具或天然幂等的工具）。
     * 既不支持对账又不可安全重试的工具，恢复时会标记 UNKNOWN 转人工。
     */
    default boolean safeToRetry() {
        return false;
    }
}
