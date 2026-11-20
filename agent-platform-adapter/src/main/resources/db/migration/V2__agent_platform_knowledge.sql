-- =====================================================================================
-- 智能体平台 · 知识文档表（PostgreSQL + pgvector）
--
-- 对应任务：tasks.md 3.3.3 —— 实现 PgVectorRetrieverAdapter（知识检索端口的生产实现），
--           含建表迁移、知识库索引与向量索引。
--
-- 与长期记忆表的区别：
--   长期记忆表按「作用域」（租户 + 归属主体）隔离，作用域由存储层强制附加；
--   知识文档表按「知识库」隔离 —— 检索端口的入参就是知识库标识，
--   它的调用方是知识服务，不存在「作用域」这层概念。
--   两张表的隔离维度不同，因此不合并成一张表 ——
--   合并会让检索侧被迫带上作用域，而检索侧根本没有作用域信息。
--
-- 向量检索：embedding 列用 pgvector 的 vector(1536) 类型，
--   配 HNSW 余弦距离索引，检索用 <=> 算子。
-- =====================================================================================

-- pgvector 扩展（若镜像已内置则该语句为幂等的 no-op）。
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS agent_platform_knowledge_document (
    -- 来源标识：命中必须可溯源，同一知识库内唯一。
    source_id       TEXT          NOT NULL,
    -- 知识库标识：检索的隔离维度。
    knowledge_id    TEXT          NOT NULL,
    -- 文档内容：命中片段的来源文本。
    content         TEXT          NOT NULL,
    -- 语义向量：pgvector 类型。
    embedding       vector(1536) NOT NULL,
    -- 创建时间。
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT pk_agent_platform_knowledge_document PRIMARY KEY (knowledge_id, source_id)
);

-- 知识库索引：检索恒带 knowledge_id = ?，使过滤走索引而非全表扫描。
CREATE INDEX IF NOT EXISTS ix_agent_platform_knowledge_document_knowledge
    ON agent_platform_knowledge_document (knowledge_id);

-- 向量索引：HNSW + 余弦距离，与检索 SQL 的 <=> 算子对应。
CREATE INDEX IF NOT EXISTS ix_agent_platform_knowledge_document_embedding
    ON agent_platform_knowledge_document
    USING hnsw (embedding vector_cosine_ops);
