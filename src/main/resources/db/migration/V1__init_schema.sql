-- =============================================================================
-- V1: Agent 工单执行引擎 · 初始 schema
-- 目标：业务域与 Agent 执行域分离，ticket_log 记录业务过程，agent_step 记录
--        Agent 执行过程，两者通过 agent_run_id 关联，不混为一谈。
-- =============================================================================

-- 向量扩展（知识库域使用）。若数据库未安装 pgvector，请先安装。
CREATE EXTENSION IF NOT EXISTS vector;

-- -----------------------------------------------------------------------------
-- 通用：updated_at 自动维护
-- -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = now();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- =============================================================================
-- 业务域
-- =============================================================================

CREATE TABLE sys_user (
    id            BIGSERIAL    PRIMARY KEY,
    username      VARCHAR(64)  NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    display_name  VARCHAR(64),
    status        SMALLINT     NOT NULL DEFAULT 1,   -- 1 启用 / 0 禁用
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TRIGGER trg_sys_user_updated_at
    BEFORE UPDATE ON sys_user
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE sys_role (
    id         BIGSERIAL   PRIMARY KEY,
    code       VARCHAR(32) NOT NULL UNIQUE,  -- EMPLOYEE / IT_SUPPORT / ADMIN
    name       VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE user_role (
    user_id BIGINT NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    role_id BIGINT NOT NULL REFERENCES sys_role(id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE ticket (
    id              BIGSERIAL    PRIMARY KEY,
    ticket_no       VARCHAR(32)  NOT NULL UNIQUE,
    title           VARCHAR(255) NOT NULL,
    description     TEXT,
    category        VARCHAR(32)  NOT NULL DEFAULT 'OTHER',   -- NETWORK / HARDWARE / ACCOUNT / SOFTWARE / OTHER
    priority        SMALLINT     NOT NULL DEFAULT 3,         -- 1 最高 / 5 最低
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING', -- PENDING / PROCESSING / RESOLVED / CLOSED
    created_by      BIGINT       NOT NULL REFERENCES sys_user(id),
    assignee_id     BIGINT       REFERENCES sys_user(id),
    -- 幂等键是最终保证：即使 Redis 失效、Agent 重试，也只能落一条工单
    idempotency_key VARCHAR(128) NOT NULL UNIQUE,
    -- 由哪个 Agent run 创建；不加外键，避免 agent_run 与 ticket 的循环依赖
    agent_run_id    BIGINT,
    version         INT          NOT NULL DEFAULT 0,         -- 乐观锁
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at     TIMESTAMPTZ
);

CREATE TRIGGER trg_ticket_updated_at
    BEFORE UPDATE ON ticket
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_ticket_created_by     ON ticket (created_by, status);
CREATE INDEX idx_ticket_assignee       ON ticket (assignee_id, status);
CREATE INDEX idx_ticket_agent_run      ON ticket (agent_run_id);

-- 业务过程记录：只管"工单发生了什么"，不管"Agent 怎么想的"
CREATE TABLE ticket_log (
    id            BIGSERIAL   PRIMARY KEY,
    ticket_id     BIGINT      NOT NULL REFERENCES ticket(id) ON DELETE CASCADE,
    from_status   VARCHAR(16),
    to_status     VARCHAR(16) NOT NULL,
    action        VARCHAR(32) NOT NULL,   -- CREATE / ASSIGN / RESOLVE / RETURN / CLOSE / REOPEN / CANCEL
    operator_id   BIGINT,
    operator_type VARCHAR(16) NOT NULL DEFAULT 'USER',  -- USER / AGENT / SYSTEM
    remark        TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_ticket_log_ticket ON ticket_log (ticket_id, created_at);

-- =============================================================================
-- Agent 执行域
-- =============================================================================

CREATE TABLE agent_run (
    id               BIGSERIAL    PRIMARY KEY,
    run_no           VARCHAR(32)  NOT NULL UNIQUE,   -- 对外展示的 run id
    user_id          BIGINT       NOT NULL REFERENCES sys_user(id),
    session_id       VARCHAR(64),
    status           VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
                                 -- PENDING / RUNNING / WAITING_APPROVAL / SUCCEEDED / FAILED / CANCELLED
    intent           VARCHAR(64),
    current_step     INT          NOT NULL DEFAULT 0,
    context_snapshot JSONB,                          -- 可恢复的最小上下文快照
    user_message     TEXT,                           -- 原始用户消息：恢复循环时必须重放
    total_tokens     INT          NOT NULL DEFAULT 0,
    token_budget     INT          NOT NULL DEFAULT 20000,
    deadline         TIMESTAMPTZ,
    version          INT          NOT NULL DEFAULT 0, -- 乐观锁：防两个实例同时恢复同一个 run
    error_message    TEXT,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at       TIMESTAMPTZ,
    finished_at      TIMESTAMPTZ
);

CREATE INDEX idx_agent_run_user   ON agent_run (user_id, created_at DESC);
CREATE INDEX idx_agent_run_status ON agent_run (status) WHERE status IN ('RUNNING', 'WAITING_APPROVAL');

CREATE TABLE agent_step (
    id                BIGSERIAL   PRIMARY KEY,
    run_id            BIGINT      NOT NULL REFERENCES agent_run(id) ON DELETE CASCADE,
    step_no           INT         NOT NULL,
    parent_step_id    BIGINT      REFERENCES agent_step(id),  -- DECISION 是父，TOOL 是子
    step_type         VARCHAR(16) NOT NULL,                   -- DECISION / TOOL / APPROVAL
    -- 只存可审计的决策摘要，不存完整隐式推理文本
    decision_summary  TEXT,
    intent            VARCHAR(64),
    action_name       VARCHAR(64),
    action_args       JSONB,
    observation       JSONB,
    status            VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                      -- PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN / SKIPPED
    -- TOOL 步骤必须在执行前生成并固化幂等键，恢复时用它反查业务表
    idempotency_key   VARCHAR(128),
    attempt           INT         NOT NULL DEFAULT 0,
    prompt_tokens     INT,
    completion_tokens INT,
    latency_ms        INT,
    error_message     TEXT,
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ,
    CONSTRAINT uk_agent_step_run_no UNIQUE (run_id, step_no),
    -- 约束：TOOL 步骤不允许没有幂等键
    CONSTRAINT ck_agent_step_tool_idem
        CHECK (step_type <> 'TOOL' OR idempotency_key IS NOT NULL)
);

CREATE INDEX idx_agent_step_run    ON agent_step (run_id, step_no);
CREATE INDEX idx_agent_step_status ON agent_step (status)
    WHERE status IN ('RUNNING', 'UNKNOWN');

-- =============================================================================
-- 知识库域
-- =============================================================================

CREATE TABLE knowledge_doc (
    id           BIGSERIAL    PRIMARY KEY,
    title        VARCHAR(255) NOT NULL,
    source_type  VARCHAR(32)  NOT NULL DEFAULT 'MANUAL',  -- MANUAL / FILE / URL
    source_uri   VARCHAR(512),
    content_hash VARCHAR(64)  NOT NULL UNIQUE,            -- SHA-256，防重复入库
    status       VARCHAR(16)  NOT NULL DEFAULT 'PENDING', -- PENDING / INDEXING / READY / FAILED
    chunk_count  INT          NOT NULL DEFAULT 0,
    created_by   BIGINT       REFERENCES sys_user(id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE knowledge_chunk (
    id         BIGSERIAL    PRIMARY KEY,
    doc_id     BIGINT       NOT NULL REFERENCES knowledge_doc(id) ON DELETE CASCADE,
    chunk_no   INT          NOT NULL,
    content    TEXT         NOT NULL,
    -- 维度取决于 embedding 模型：bge-m3 / text-embedding-v3 常用 1024
    embedding  vector(1024),
    metadata   JSONB,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_knowledge_chunk UNIQUE (doc_id, chunk_no)
);

-- 数据量小的时候先走精确检索，不要为技术栈而加复杂度。
-- 等压测证明有必要再启用 HNSW：
-- CREATE INDEX idx_knowledge_chunk_embedding ON knowledge_chunk
--     USING hnsw (embedding vector_cosine_ops);