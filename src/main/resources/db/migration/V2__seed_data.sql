-- =============================================================================
-- V2: 最小种子数据（演示用）
-- 注意：
--   1) password_hash 为示例占位，接入登录后请重置为真实 BCrypt 值；
--   2) content_hash 直接写固定的 64 位 hex，避免依赖 pgcrypto 的 digest()。
-- =============================================================================

INSERT INTO sys_role (code, name) VALUES
    ('EMPLOYEE',   '普通员工'),
    ('IT_SUPPORT', 'IT 支持'),
    ('ADMIN',      '管理员')
ON CONFLICT (code) DO NOTHING;

INSERT INTO sys_user (username, password_hash, display_name, status) VALUES
    ('alice', 'PLACEHOLDER_REPLACE_ME', 'Alice', 1),
    ('bob',   'PLACEHOLDER_REPLACE_ME', 'Bob',   1)
ON CONFLICT (username) DO NOTHING;

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM sys_user u
JOIN sys_role r ON r.code = 'EMPLOYEE'
WHERE u.username = 'alice'
ON CONFLICT DO NOTHING;

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM sys_user u
JOIN sys_role r ON r.code = 'IT_SUPPORT'
WHERE u.username = 'bob'
ON CONFLICT DO NOTHING;

-- 一条知识库样例（chunk 的 embedding 由入库任务生成，这里不预置向量）
INSERT INTO knowledge_doc (title, source_type, source_uri, content_hash, status, created_by)
SELECT
    '无法连接公司内网排查指引',
    'MANUAL',
    NULL,
    '9f2c8e1a5b7d3c4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e',
    'READY',
    u.id
FROM sys_user u
WHERE u.username = 'bob'
ON CONFLICT (content_hash) DO NOTHING;