-- =====================================================================================
-- 智能体平台 · 闭环任务表（PostgreSQL）
--
-- 对应任务：tasks.md T3 —— 实现 JdbcLoopTaskTableAdapter（闭环任务表端口的生产实现）。
--
-- 【追加式语义是这张表的根本性质】
-- 状态变化表现为 INSERT 而非 UPDATE —— 因此「首次失败记录永不被覆盖」
-- 在数据模型层面就不可能发生，而不是靠约定或触发器保证。
--
-- 【为什么状态记录与任务项分表】
-- 任务项表存「有哪些任务项」这一静态事实；状态记录表存「它们经历了什么」。
-- 分表让「当前状态」成为「最新一条记录」这一派生概念，
-- 而不是一个会被并发覆盖的可变字段。
--
-- 【为什么带 tenant_id 但本期单租户】
-- 本期只有单一租户，但先立字段：多租户隔离一旦上线就需要回填历史数据，
-- 而回填比「一开始就有」贵得多。存储层按 tenant_id 强制附加过滤条件。
-- =====================================================================================

-- 闭环任务项 —— 一次待闭环问题的静态标识。
CREATE TABLE IF NOT EXISTS agent_platform_loop_task (
    -- 任务项标识：闭环内的唯一键。
    task_id         TEXT          NOT NULL,
    -- 租户标识：多租户隔离维度。本期单租户，恒为默认值。
    tenant_id       TEXT          NOT NULL DEFAULT 'default',
    -- 任务标题：人读。
    title           TEXT          NOT NULL,
    -- 首次创建时间。
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT pk_agent_platform_loop_task PRIMARY KEY (task_id)
);

-- 租户索引：查询恒带 tenant_id = ?，使过滤走索引而非全表扫描。
CREATE INDEX IF NOT EXISTS ix_agent_platform_loop_task_tenant
    ON agent_platform_loop_task (tenant_id);

-- 闭环状态记录 —— 状态变化的追加式事件流。
CREATE TABLE IF NOT EXISTS agent_platform_loop_state_record (
    -- 记录标识：单条状态变化的唯一键。
    record_id       TEXT          NOT NULL,
    -- 所属任务项。
    task_id         TEXT          NOT NULL,
    -- 租户标识：多租户隔离维度。
    tenant_id       TEXT          NOT NULL DEFAULT 'default',
    -- 流转到的状态标识（todo/done/resolve/reopen/block/reject）。
    state           TEXT          NOT NULL,
    -- 发起流转的角色标识（find/fix/verify/business/supervisor）。
    role            TEXT          NOT NULL,
    -- 证据包：JSON 序列化的字段集合。
    evidence        TEXT          NOT NULL,
    -- 证据采集方标识。
    collected_by    TEXT          NOT NULL,
    -- 证据采集时间。
    collected_at    TIMESTAMPTZ   NOT NULL,
    -- 版本三元组：JSON 序列化的绑定。
    version_binding TEXT          NOT NULL,
    -- 流转发生时间。
    occurred_at     TIMESTAMPTZ   NOT NULL,
    CONSTRAINT pk_agent_platform_loop_state_record PRIMARY KEY (record_id),
    CONSTRAINT fk_agent_platform_loop_state_record_task
        FOREIGN KEY (task_id) REFERENCES agent_platform_loop_task (task_id)
);

-- 按任务项查轨迹：恒带 task_id = ? 且按时间升序，使查询走索引且顺序确定。
CREATE INDEX IF NOT EXISTS ix_agent_platform_loop_state_record_task_time
    ON agent_platform_loop_state_record (task_id, occurred_at);

-- 按当前状态查待办：状态过滤是轮询的主路径。
CREATE INDEX IF NOT EXISTS ix_agent_platform_loop_state_record_state
    ON agent_platform_loop_state_record (tenant_id, state);

-- 闭环版本绑定 —— 版本三元组与证据的关联生命周期不同，故分开存储。
CREATE TABLE IF NOT EXISTS agent_platform_loop_version_binding (
    -- 所属任务项。
    task_id         TEXT          NOT NULL,
    -- 租户标识。
    tenant_id       TEXT          NOT NULL DEFAULT 'default',
    -- 代码提交标识。
    code_commit     TEXT,
    -- 目标构建标识：修复交付时声明要部署的构建。
    target_build    TEXT,
    -- 部署构建标识：测试环境上实际运行的构建。
    deployed_build  TEXT,
    -- 复验环境标识。
    verify_env      TEXT,
    -- 更新时间。
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT pk_agent_platform_loop_version_binding PRIMARY KEY (task_id)
);

-- 租户索引：版本绑定查询恒带 tenant_id 过滤。
CREATE INDEX IF NOT EXISTS ix_agent_platform_loop_version_binding_tenant
    ON agent_platform_loop_version_binding (tenant_id);
