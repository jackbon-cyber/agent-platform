-- =====================================================================================
-- V6: 审批门禁所需的字段
--
-- 为什么不在代码里「还原」这些值：
--   V4 的 agent_hitl_approval 只存了决定相关列。若读取时用默认值补齐风险级别与期限，
--   那么「这条批准何时过期」就变成由读代码的人猜出来的，而不是库里的一个事实。
--   过期判断直接决定一个不可撤销动作是否放行，它必须是可查证的存储事实。
-- =====================================================================================

ALTER TABLE agent_hitl_approval
    ADD COLUMN IF NOT EXISTS requested_by TEXT,
    ADD COLUMN IF NOT EXISTS risk_level   TEXT,
    ADD COLUMN IF NOT EXISTS expires_at   TIMESTAMPTZ;

-- 已有行回填：期限取请求时刻 + 24 小时，风险级别按「需审批」保守处理。
UPDATE agent_hitl_approval
   SET expires_at = requested_at + INTERVAL '24 hours'
 WHERE expires_at IS NULL;

UPDATE agent_hitl_approval
   SET risk_level = 'REQUIRES_APPROVAL'
 WHERE risk_level IS NULL;

UPDATE agent_hitl_approval
   SET requested_by = 'legacy'
 WHERE requested_by IS NULL;

ALTER TABLE agent_hitl_approval
    ALTER COLUMN expires_at SET NOT NULL,
    ALTER COLUMN risk_level SET NOT NULL,
    ALTER COLUMN requested_by SET NOT NULL;

-- 风险级别只能是这三种：多一个未定义的值就等于多一条无人审查的路径。
ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS ck_hitl_risk_level;

ALTER TABLE agent_hitl_approval
    ADD CONSTRAINT ck_hitl_risk_level
        CHECK (risk_level IN ('READ_ONLY', 'REQUIRES_APPROVAL', 'HIGH_RISK'));

-- 状态只能是这三种。过期不是状态：它由 expires_at 与当前时刻计算。
ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS ck_hitl_status;

ALTER TABLE agent_hitl_approval
    ADD CONSTRAINT ck_hitl_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'));

-- 已决定的必须有决定人与时刻；待审批的不得伪造决定。
ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS ck_hitl_decision;

ALTER TABLE agent_hitl_approval
    ADD CONSTRAINT ck_hitl_decision CHECK (
        (status = 'PENDING' AND decided_at IS NULL AND decided_by IS NULL)
        OR (status IN ('APPROVED', 'REJECTED') AND decided_at IS NOT NULL AND decided_by IS NOT NULL)
    );

-- 同一调用只能有一张待审批单：两张互相矛盾的审批会让执行方无法判断信谁。
--
-- 为什么必须先删掉 V4 的 uk_hitl_tool_call：
--   它限制「一个调用一辈子只能有一张审批单」，于是拒绝之后无法重新申请。
--   而决定是不可逆的，改主意只能靠新申请 —— 那条约束会让流程直接死锁。
--   真正需要的约束是「同时只有一张待审批」，由下面的部分索引表达。
ALTER TABLE agent_hitl_approval
    DROP CONSTRAINT IF EXISTS uk_hitl_tool_call;

CREATE UNIQUE INDEX IF NOT EXISTS uk_hitl_pending_per_call
    ON agent_hitl_approval (tenant_id, tool_call_id)
    WHERE status = 'PENDING';

COMMENT ON COLUMN agent_hitl_approval.expires_at IS
    '批准的有效期限。过期由当前时刻与此列比较得出，不写回状态。';
