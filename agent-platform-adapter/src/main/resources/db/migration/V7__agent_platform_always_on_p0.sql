-- =====================================================================================
-- V7: 常驻 Agent P0 主链路（事件去重、Turn 租约、单一对外出口）
--
-- 对应变更：add-always-on-p0-main-chain
-- 对应决策：docs/adr/ADR-0013-always-on-p0-main-chain.md
--
-- 横切约束沿用 V4：全部带 tenant_id、时间戳由应用侧 Clock 写入、
-- 唯一约束由数据库原子保证（不允许先查后插）。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 渠道事件去重事实源
--    重复投递（网络重试、客户端重试）返回既有事件，不创建第二条指令。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_inbound_event (
    id                 TEXT        NOT NULL,
    tenant_id          TEXT        NOT NULL,
    channel_type       TEXT        NOT NULL,
    external_event_id  TEXT        NOT NULL,
    session_id         TEXT        NOT NULL,
    trust_level        TEXT        NOT NULL,
    payload            JSONB       NOT NULL,
    received_at        TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_inbound_event_identity
        UNIQUE (tenant_id, channel_type, external_event_id),
    CONSTRAINT ck_inbound_event_trust
        CHECK (trust_level IN ('USER_DIRECT', 'UNTRUSTED_EXTERNAL', 'AGENT_PEER'))
);

CREATE INDEX IF NOT EXISTS idx_inbound_event_session
    ON agent_inbound_event (tenant_id, session_id, received_at);

-- -------------------------------------------------------------------------------------
-- 2. 会话 Turn 租约
--    部分唯一索引保证同一会话同时至多一条未释放租约；过期由 expires_at 计算。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_turn_lease (
    id              TEXT        NOT NULL,
    tenant_id       TEXT        NOT NULL,
    session_id      TEXT        NOT NULL,
    instruction_id  TEXT        NOT NULL,
    owner           TEXT        NOT NULL,
    priority        TEXT        NOT NULL,
    acquired_at     TIMESTAMPTZ NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    released_at     TIMESTAMPTZ,
    PRIMARY KEY (id),
    CONSTRAINT ck_turn_lease_priority CHECK (priority IN ('NORMAL', 'USER_INTERRUPT')),
    CONSTRAINT ck_turn_lease_window CHECK (expires_at > acquired_at)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_turn_lease_active_session
    ON agent_turn_lease (tenant_id, session_id)
    WHERE released_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_turn_lease_expired
    ON agent_turn_lease (expires_at)
    WHERE released_at IS NULL;

-- -------------------------------------------------------------------------------------
-- 3. SendToUser 单一出口的有序投递
--    sequence 由数据库序列分配，保证并发下严格递增且无重复。
-- -------------------------------------------------------------------------------------
CREATE SEQUENCE IF NOT EXISTS agent_user_delivery_seq START WITH 1;

CREATE TABLE IF NOT EXISTS agent_user_delivery (
    event_id        TEXT        NOT NULL,
    tenant_id       TEXT        NOT NULL,
    session_id      TEXT        NOT NULL,
    sequence_no     BIGINT      NOT NULL DEFAULT nextval('agent_user_delivery_seq'),
    payload         JSONB       NOT NULL,
    tool_call_id    TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (event_id),
    CONSTRAINT uk_user_delivery_session_sequence
        UNIQUE (tenant_id, session_id, sequence_no),
    CONSTRAINT ck_user_delivery_sequence CHECK (sequence_no >= 1)
);

CREATE INDEX IF NOT EXISTS idx_user_delivery_session
    ON agent_user_delivery (tenant_id, session_id, sequence_no);

-- -------------------------------------------------------------------------------------
-- 4. 审批状态扩展：EXPIRED 与决定约束
--    V4 注释已预留 EXPIRED；V6 收紧的 ck_hitl_status / ck_hitl_decision 在此同步扩展。
-- -------------------------------------------------------------------------------------
ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS ck_hitl_status;

ALTER TABLE agent_hitl_approval
    ADD CONSTRAINT ck_hitl_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'));

ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS ck_hitl_decision;

ALTER TABLE agent_hitl_approval
    ADD CONSTRAINT ck_hitl_decision CHECK (
        (status = 'PENDING' AND decided_at IS NULL AND decided_by IS NULL)
        OR (status IN ('APPROVED', 'REJECTED', 'EXPIRED')
            AND decided_at IS NOT NULL AND decided_by IS NOT NULL)
    );
