package com.agentticket.common.enums;

/**
 * Agent 步骤类型。
 *
 * <p>一次 LLM 决策（DECISION）是父步骤；它触发的每个 Tool 调用（TOOL）是子步骤，
 * 通过 {@code agent_step.parent_step_id} 关联。这样既能表达"一次决策触发多个工具"，
 * 又不需要把审计拆成两张表。
 */
public enum StepType {

    /** 模型决策：产出 intent + 选择工具 + 参数。 */
    DECISION,

    /** 工具执行：可能产生业务副作用。 */
    TOOL,

    /** 人工审批：高风险操作挂起等待。 */
    APPROVAL
}