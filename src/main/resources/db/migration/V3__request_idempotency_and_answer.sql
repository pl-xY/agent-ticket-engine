-- =============================================================================
-- V3: 请求级幂等与最终回答持久化
--
-- 背景：
--   1) 原有的幂等键是 runId:stepNo，只在单次 run 内有效。客户端因网络重试
--      重复提交同一句话时会创建新 run → 新 key → 重复建单。
--      这里为 /api/agent/runs 增加请求级幂等键（Idempotency-Key 请求头），
--      同一用户同一请求键只允许一个 run。
--   2) 请求级幂等重放时，需要把第一次执行的最终回答原样返回，因此把
--      final_answer 持久化到 agent_run，而不是只存在内存/响应里。
-- =============================================================================

ALTER TABLE agent_run ADD COLUMN request_key  VARCHAR(128);
ALTER TABLE agent_run ADD COLUMN final_answer TEXT;

-- 同一用户的同一请求键只允许存在一个 run；未携带请求键（NULL）时不参与约束。
CREATE UNIQUE INDEX uk_agent_run_user_request
    ON agent_run (user_id, request_key)
    WHERE request_key IS NOT NULL;
