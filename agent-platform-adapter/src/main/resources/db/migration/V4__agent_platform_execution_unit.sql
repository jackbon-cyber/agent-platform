-- =====================================================================================
-- 智能体平台 · 执行单元表（Agent Execution Unit）
--
-- 对应变更：execution-domain-core
-- 对应决策：docs/adr/ADR-0012-agent-execution-unit.md
-- 对应术语：docs/GLOSSARY.md 第五节「执行单元」
--
-- 这套表回答的是「执行到哪了、工具是否重复调了、失败从哪恢复、谁说了什么」，
-- 与心智状态表（回答「它怎么想、记得什么」）是不同限界上下文：
--   心智状态：跨会话、长期、带置信度、可纠正
--   执行事实：单会话/单指令、短期、确定、只追加或按版本更新
-- 二者不可互相写入 —— 快照表里出现「用户偏好」这类字段就说明边界被破坏了。
--
-- 横切约束（每一张表都必须满足）：
--   1. 全部带 tenant_id，且纳入索引与唯一键前缀；
--   2. 全部带 revision 乐观锁列，更新必须 WHERE revision = ?；
--   3. 时间戳由应用侧 Clock 写入（PostgreSQL 没有 MySQL 的 ON UPDATE）。
--
-- 与 MySQL 版本的差异（材料给出的是 MySQL DDL，直接照抄会出错）：
--   datetime -> TIMESTAMPTZ；json -> JSONB；去掉 ENGINE / ON UPDATE CURRENT_TIMESTAMP。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 会话聚合根
--    version 是「智能体版本」（文本），revision 是「本实体的乐观锁版本」（整数）。
--    两个「版本」必须不同名，否则「版本冲突」与「智能体升级」无法区分。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_session (
    id              TEXT        NOT NULL,
    tenant_id       TEXT        NOT NULL,
    agent_name      TEXT        NOT NULL,
    agent_version   TEXT        NOT NULL,
    user_id         TEXT        NOT NULL,
    -- 活跃是唯一非终态；完成/失败/取消三者处置不同，因此分开而不是合成一个 TERMINATED。
    status          TEXT        NOT NULL,
    revision        BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL,
    terminated_at   TIMESTAMPTZ,
    PRIMARY KEY (id),
    CONSTRAINT ck_agent_session_revision CHECK (revision >= 0)
);

CREATE INDEX IF NOT EXISTS idx_agent_session_tenant_agent
    ON agent_session (tenant_id, agent_name);

-- -------------------------------------------------------------------------------------
-- 2. 指令（任务状态机）
--    revision 用于条件更新；plan_cursor 是恢复的关键。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_instruction (
    id                            TEXT        NOT NULL,
    tenant_id                     TEXT        NOT NULL,
    session_id                    TEXT        NOT NULL,
    goal                          TEXT        NOT NULL,
    plan_json                     JSONB,
    status                        TEXT        NOT NULL,
    plan_cursor                   INTEGER     NOT NULL DEFAULT 0,
    retry_count                   INTEGER     NOT NULL DEFAULT 0,
    deadline_at                   TIMESTAMPTZ,
    revision                      BIGINT      NOT NULL DEFAULT 0,
    last_transition_by            TEXT,
    last_transition_reason        TEXT,
    -- 补偿指令指向它要补偿的原指令：每一次副作用有独立生命周期。
    compensation_for_instruction  TEXT,
    created_at                    TIMESTAMPTZ NOT NULL,
    updated_at                    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_agent_instruction_cursor CHECK (plan_cursor >= 0),
    CONSTRAINT ck_agent_instruction_retry CHECK (retry_count >= 0),
    CONSTRAINT ck_agent_instruction_revision CHECK (revision >= 0)
);

CREATE INDEX IF NOT EXISTS idx_agent_instruction_session
    ON agent_instruction (tenant_id, session_id);

-- -------------------------------------------------------------------------------------
-- 3. 消息事实（只追加）
--    复合索引服务于「按会话分页、按时间读取」这一唯一查询模式。
--    写权限（UPDATE/DELETE）不授予应用角色 —— 约定必须由权限强制，
--    否则「只追加」迟早被一条顺手写的 UPDATE 破坏。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_message (
    id              TEXT        NOT NULL,
    tenant_id       TEXT        NOT NULL,
    session_id      TEXT        NOT NULL,
    instruction_id  TEXT,
    sequence_no     BIGINT      NOT NULL,
    sender_type     TEXT        NOT NULL,
    message_kind    TEXT        NOT NULL,
    payload         JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (id),
    -- 会话内序号唯一：重复写入是重放同一条事实，应当被拦下。
    CONSTRAINT uk_agent_message_sequence UNIQUE (tenant_id, session_id, sequence_no),
    CONSTRAINT ck_agent_message_sequence CHECK (sequence_no >= 1)
);

CREATE INDEX IF NOT EXISTS idx_agent_message_session_time
    ON agent_message (tenant_id, session_id, sequence_no);

-- -------------------------------------------------------------------------------------
-- 4. 工具调用流水（防重核心）
--    idempotency_key = tenant | session | instruction | step | tool
--    唯一约束在数据库层面直接拦截重复请求。
--
--    deadline_at + (status, deadline_at) 索引：恢复守护靠它找到
--    「可能已发生但未回写」的调用，没有索引就只能全表扫描。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS tool_call_record (
    id               TEXT        NOT NULL,
    tenant_id        TEXT        NOT NULL,
    session_id       TEXT        NOT NULL,
    instruction_id   TEXT        NOT NULL,
    step_id          TEXT        NOT NULL,
    tool_id          TEXT        NOT NULL,
    attempt          INTEGER     NOT NULL DEFAULT 1,
    input_args       JSONB       NOT NULL,
    output_result    JSONB,
    status           TEXT        NOT NULL,
    idempotency_key  TEXT        NOT NULL,
    deadline_at      TIMESTAMPTZ,
    revision         BIGINT      NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (id),
    -- 防重核心：同一逻辑步骤的任意次重试都命中这一条。
    CONSTRAINT uk_tool_call_idempotency UNIQUE (tenant_id, idempotency_key),
    CONSTRAINT ck_tool_call_attempt CHECK (attempt >= 1),
    CONSTRAINT ck_tool_call_revision CHECK (revision >= 0)
);

CREATE INDEX IF NOT EXISTS idx_tool_call_session
    ON tool_call_record (tenant_id, session_id);

CREATE INDEX IF NOT EXISTS idx_tool_call_stale
    ON tool_call_record (status, deadline_at);

-- -------------------------------------------------------------------------------------
-- 5. 恢复快照
--    checkpoint_version 参与条件更新：过期快照不得覆盖更新的执行状态。
--    唯一键是 (tenant_id, session_id, instruction_id) —— 每条指令一份最新快照。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_state (
    id                  TEXT        NOT NULL,
    tenant_id           TEXT        NOT NULL,
    session_id          TEXT        NOT NULL,
    instruction_id      TEXT        NOT NULL,
    plan_cursor         INTEGER     NOT NULL DEFAULT 0,
    business_vars       JSONB,
    pending_call_ids    JSONB,
    checkpoint_version  BIGINT      NOT NULL DEFAULT 0,
    updated_at          TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_agent_state_scope UNIQUE (tenant_id, session_id, instruction_id),
    CONSTRAINT ck_agent_state_cursor CHECK (plan_cursor >= 0),
    CONSTRAINT ck_agent_state_checkpoint CHECK (checkpoint_version >= 0)
);

-- -------------------------------------------------------------------------------------
-- 6. 发件箱（Outbox）
--    解决「数据库提交了，MQ 没发出去」的双写窗口：
--    事件与业务数据在同一事务里落库，再由投递器扫表推送。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS outbox_event (
    id             TEXT        NOT NULL,
    tenant_id      TEXT        NOT NULL,
    aggregate_type TEXT        NOT NULL,
    aggregate_id   TEXT        NOT NULL,
    event_type     TEXT        NOT NULL,
    payload        JSONB       NOT NULL,
    -- 投递状态与重试次数：PENDING / SENT / FAILED。
    status         TEXT        NOT NULL DEFAULT 'PENDING',
    attempt        INTEGER     NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ NOT NULL,
    sent_at        TIMESTAMPTZ,
    PRIMARY KEY (id),
    CONSTRAINT ck_outbox_attempt CHECK (attempt >= 0)
);

-- 投递器只扫未发送的事件：部分索引让扫描量与积压量成正比，而不是与历史总量。
CREATE INDEX IF NOT EXISTS idx_outbox_pending
    ON outbox_event (tenant_id, created_at)
    WHERE status = 'PENDING';

-- -------------------------------------------------------------------------------------
-- 7. 人工审批（HITL）
--    高危工具（发邮件、扣款、改核心数据）不能由模型直接定。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_hitl_approval (
    id              TEXT        NOT NULL,
    tenant_id       TEXT        NOT NULL,
    session_id      TEXT        NOT NULL,
    instruction_id  TEXT        NOT NULL,
    tool_call_id    TEXT        NOT NULL,
    tool_id         TEXT        NOT NULL,
    -- PENDING / APPROVED / REJECTED / EXPIRED。
    status          TEXT        NOT NULL,
    requested_at    TIMESTAMPTZ NOT NULL,
    decided_at      TIMESTAMPTZ,
    decided_by      TEXT,
    decision_note   TEXT,
    PRIMARY KEY (id),
    CONSTRAINT uk_hitl_tool_call UNIQUE (tenant_id, tool_call_id)
);

CREATE INDEX IF NOT EXISTS idx_hitl_pending
    ON agent_hitl_approval (tenant_id, requested_at)
    WHERE status = 'PENDING';

-- -------------------------------------------------------------------------------------
-- 8. 消息表的写权限收紧
--    只授予 SELECT / INSERT：审计要的是「当时发生了什么」，
--    允许 UPDATE 就等于允许篡改历史。
--    注：仅在存在对应角色时执行，避免迁移在无该角色的环境中失败。
-- -------------------------------------------------------------------------------------
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'agent_platform_app') THEN
        REVOKE UPDATE, DELETE ON agent_message FROM agent_platform_app;
        GRANT SELECT, INSERT ON agent_message TO agent_platform_app;
    END IF;
END
$$;
