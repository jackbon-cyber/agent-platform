-- =====================================================================================
-- V5: 执行单元的副作用安全（发件箱投递约束与索引）
--
-- 为什么不改 V4：
--   已发布的迁移脚本是不可变的历史。已经执行过 V4 的库不会重跑它，
--   修改它只会让「新库」与「老库」的结构悄悄分叉。
--   因此修正一律以新脚本追加。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 发件箱状态收紧为 PENDING / SENT
--
--    失败不是独立状态：投递失败的事件仍是 PENDING，只是 attempt 递增。
--    如果允许 FAILED，投递器就得多判断一种「失败要不要再试」的分支，
--    而答案永远是要 —— 发件箱的语义就是「直到发出去为止」。
--    留着 FAILED 只会诱导实现把它当成终态而丢事件。
-- -------------------------------------------------------------------------------------
ALTER TABLE outbox_event
    DROP CONSTRAINT IF EXISTS ck_outbox_status;

ALTER TABLE outbox_event
    ADD CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'SENT'));

-- 已发送的事件必须有发送时刻；未发送的不得伪造发送时刻。
ALTER TABLE outbox_event
    DROP CONSTRAINT IF EXISTS ck_outbox_sent_at;

ALTER TABLE outbox_event
    ADD CONSTRAINT ck_outbox_sent_at CHECK (
        (status = 'SENT' AND sent_at IS NOT NULL)
        OR (status = 'PENDING' AND sent_at IS NULL)
    );

-- -------------------------------------------------------------------------------------
-- 2. 投递器的取件索引
--
--    V4 的部分索引已覆盖「按租户取待发送」。这里再补一条按 (status, created_at)
--    的全局索引：单实例部署（不按租户分片）时，投递器跨租户取件也走索引，
--    否则会退化为全表扫描。
-- -------------------------------------------------------------------------------------
CREATE INDEX IF NOT EXISTS idx_outbox_dispatch
    ON outbox_event (created_at)
    WHERE status = 'PENDING';

-- -------------------------------------------------------------------------------------
-- 3. 调用流水的未知态检索
--
--    结果未知的调用需要被人工或查证器找出并处置。
--    与过期调用的索引不同：这里按状态取，不依赖期限。
-- -------------------------------------------------------------------------------------
CREATE INDEX IF NOT EXISTS idx_tool_call_unknown
    ON tool_call_record (tenant_id, updated_at)
    WHERE status IN ('UNKNOWN', 'TIMEOUT');

COMMENT ON TABLE outbox_event IS
    '事务性发件箱：事件与业务事实同事务落库，由投递器至少一次推送，消费方按 id 去重。';
