package com.agentticket.agent.tool;

import com.agentticket.common.security.CurrentUser;

/**
 * Tool 执行上下文，由 Agent 执行引擎构造，模型无法篡改。
 *
 * @param runId         当前 Agent run 的数据库 id
 * @param stepNo        当前 TOOL step 的步骤号
 * @param user          经过认证的当前用户（不是模型传的 userId）
 * @param idempotencyKey 恢复时必须保持不变的幂等键，约定为 "runId:stepNo"
 */
public record ToolContext(
        long runId,
        int stepNo,
        CurrentUser user,
        String idempotencyKey
) {
}