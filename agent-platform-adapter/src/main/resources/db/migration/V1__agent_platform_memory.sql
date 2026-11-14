-- =====================================================================================
-- 智能体平台 · 长期记忆表（PostgreSQL + pgvector）
--
-- 对应任务：tasks.md 5.2 —— 实现长期记忆存储的默认实现（PostgreSQL + pgvector），
--           含建表迁移、作用域索引与向量索引。
--
-- 作用域隔离（裁决 R-T5-1）：所有读写 SQL 都带
--   WHERE tenant_id = ? AND owner_key = ?
-- 本迁移为此建复合作用域索引，使强制过滤走索引而非全表扫描。
--
-- 向量检索：embedding 列用 pgvector 的 vector(1536) 类型，
--   配 HNSW 余弦距离索引，检索用 <=> 算子。
-- =====================================================================================

-- pgvector 扩展（若镜像已内置则该语句为幂等的 no-op）。
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS agent_platform_long_term_memory (
    -- 记录标识（UUID 文本）。
    id              TEXT          NOT NULL,
    -- 租户标识：作用域的第一个维度。
    tenant_id       TEXT          NOT NULL,
    -- 归属主体标识：作用域的第二个维度。
    owner_key       TEXT          NOT NULL,
    -- 记忆内容。
    content         TEXT          NOT NULL,
    -- 语义向量：pgvector 类型。
    embedding       vector(1536) NOT NULL,
    -- 权重，取值区间 [0, 1]。
    weight          DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    -- 创建时间。
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- 软删除标记：遗忘与归并都不物理删除，保留归档可追溯。
    forgotten       BOOLEAN       NOT NULL DEFAULT FALSE,
    CONSTRAINT pk_agent_platform_long_term_memory PRIMARY KEY (id),
    CONSTRAINT ck_agent_platform_long_term_memory_weight CHECK (weight >= 0.0 AND weight <= 1.0)
);

-- 作用域索引：强制过滤（tenant_id + owner_key）走索引。
-- 这是 R-T5-1 在数据库侧的落地 —— 过滤条件不是可选的 WHERE，而是索引的入口。
CREATE INDEX IF NOT EXISTS ix_agent_platform_long_term_memory_scope
    ON agent_platform_long_term_memory (tenant_id, owner_key);

-- 作用域 + 活跃标记的复合索引：检索恒带 forgotten = FALSE。
CREATE INDEX IF NOT EXISTS ix_agent_platform_long_term_memory_scope_active
    ON agent_platform_long_term_memory (tenant_id, owner_key, forgotten);

-- 作用域 + 时间索引：用于按时间排序与最近记忆查询。
CREATE INDEX IF NOT EXISTS ix_agent_platform_long_term_memory_scope_created
    ON agent_platform_long_term_memory (tenant_id, owner_key, created_at DESC);

-- 向量索引：HNSW + 余弦距离，与检索 SQL 的 <=> 算子对应。
CREATE INDEX IF NOT EXISTS ix_agent_platform_long_term_memory_embedding
    ON agent_platform_long_term_memory
    USING hnsw (embedding vector_cosine_ops);
