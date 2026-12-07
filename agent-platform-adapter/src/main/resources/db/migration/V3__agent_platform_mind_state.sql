-- =====================================================================================
-- 智能体平台 · 心智状态表与溯源映射表（PostgreSQL + pgvector）
--
-- 对应任务：tasks.md —— 实现心智状态与溯源端口的 adapter 实现，
--           含建表迁移、作用域索引与语义指纹索引。
--
-- 与长期记忆表、知识文档表的区别：
--   长期记忆表承载「发生过的事」（原始事件），知识文档表承载「外部世界是什么」，
--   而本表承载「系统对某个人的推断」——
--   推断可错、可纠正、可归档，因此本表多了一个 archived 标记列。
--
-- 作用域隔离：与长期记忆表同一口径 —— 所有读写 SQL 都带
--   WHERE tenant_id = ? AND owner_key = ?
-- 心智状态记的是「对某个人的判断」，一旦跨用户可见就是隐私事故，
-- 因此本表为作用域复合索引。
--
-- 语义指纹（fingerprint）：状态的幂等键是「维度 + 归一化取值」，
--   而不是调用方给的标识 —— 提炼流程会重试，
--   同一句判断被提炼两次必须只对应一份生效状态。
--   本索引让「按指纹命中已有状态」走索引而非全表扫描。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS agent_platform_mind_state (
    -- 行标识：物理行的唯一标识（代理键）。
    -- 为什么不让逻辑状态标识直接做主键：
    --   覆写一次状态要保留两个版本 —— 旧的归档版本与新的活跃版本。
    --   若主键就是逻辑标识，两者无法共存于同一行，
    --   于是「先归档旧版本再写入新版本」只能退化为「原地覆盖」，
    --   旧取值就此消失 —— 而「当初为什么这么判断」再也回答不了。
    --   引入代理键后，同一逻辑标识的多个版本各占一行，
    --   由 archived 标记区分活跃与归档。
    row_id         TEXT          NOT NULL,
    -- 状态标识：逻辑状态的身份，跨版本不变。
    id             TEXT          NOT NULL,
    -- 租户标识：作用域的第一个维度。
    tenant_id       TEXT          NOT NULL,
    -- 归属主体标识：作用域的第二个维度。
    owner_key       TEXT          NOT NULL,
    -- 状态维度标签（emotion / relationship / preference / turning_point / trust）。
    dimension       TEXT          NOT NULL,
    -- 状态取值：对当前主体的判断内容。
    -- 列名带 state_ 前缀而不是直接叫 value ——
    --   VALUE 是 SQL 标准保留字（H2 与 PostgreSQL 都把它当关键字），
    --   作为裸标识符会导致建表语句直接语法报错。
    --   列名只是存储侧的叫法，契约层的取值字段仍叫 value。
    state_value     TEXT          NOT NULL,
    -- 置信度，取值区间 [0, 1]。
    confidence      DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    -- 发生时间。
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- 纠正标记：用户指出「这条判断不对」后被置为真。
    corrected       BOOLEAN       NOT NULL DEFAULT FALSE,
    -- 语义指纹：维度 + 归一化取值，状态的幂等键。
    fingerprint     TEXT          NOT NULL,
    -- 活跃键：唯一标识「某个逻辑状态标识的活跃版本」的那一行。
    --
    -- 为什么需要这一列：
    --   「一个逻辑状态标识同时只能有一个活跃版本」这条不变量，
    --   必须由数据库来强制 —— 只靠应用层的「先归档再写入」两步语句，
    --   两个并发写者会同时观察到「没有活跃行」，
    --   然后各自插入一条活跃行，于是同一逻辑状态出现两个活跃版本。
    --   而「byDimension 返回的是当前生效的判断」这条语义一旦被破坏，
    --   系统就无法回答「此刻该怎么理解这个人」。
    --
    -- 为什么用「可空的唯一列」而不是「部分唯一索引 WHERE archived = FALSE」：
    --   部分唯一索引是 PostgreSQL 的写法，H2 不支持 ——
    --   而本表必须在另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上
    --   被完整执行，否则这些语义只在本机拉不到 pgvector 镜像时才有覆盖。
    --   活跃行填 active_key、归档行填 NULL：
    --   SQL 标准下唯一约束视多个 NULL 为互不相等，
    --   因此归档历史可以有多行，而活跃版本只有一行 ——
    --   两种引擎行为一致。
    active_key      TEXT          NULL,
    -- 归档标记：覆写前的旧取值移入归档 —— 归档不是删除，内容仍可回查。
    archived        BOOLEAN       NOT NULL DEFAULT FALSE,
    CONSTRAINT pk_agent_platform_mind_state PRIMARY KEY (row_id),
    CONSTRAINT ux_agent_platform_mind_state_active_key UNIQUE (active_key),
    CONSTRAINT ck_agent_platform_mind_state_confidence CHECK (confidence >= 0.0 AND confidence <= 1.0)
);

-- 逻辑标识索引：按标识查找某条状态的活跃版本。
-- 覆写会产生同一逻辑标识的多行（一条归档 + 一条活跃），
-- 因此这个索引不能唯一 —— 查活跃版本时由 archived = FALSE 收窄。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_id
    ON agent_platform_mind_state (tenant_id, owner_key, id, archived);

-- 作用域索引：强制过滤（tenant_id + owner_key）走索引。
-- 这是作用域纪律在数据库侧的落地 —— 过滤条件不是可选的 WHERE，而是索引的入口。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_scope
    ON agent_platform_mind_state (tenant_id, owner_key);

-- 作用域 + 维度 + 活跃标记的复合索引：按维度查询恒带 archived = FALSE。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_scope_dimension_active
    ON agent_platform_mind_state (tenant_id, owner_key, dimension, archived);

-- 作用域 + 时间索引：按发生时间倒序取当前活跃状态。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_scope_created
    ON agent_platform_mind_state (tenant_id, owner_key, created_at DESC);

-- 语义指纹索引：按指纹命中已有状态走索引 ——
-- 「重复提炼必须更新而不是新增副本」这条幂等要求靠它成立。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_fingerprint
    ON agent_platform_mind_state (tenant_id, owner_key, fingerprint);

CREATE TABLE IF NOT EXISTS agent_platform_mind_state_provenance (
    -- 心智状态标识。
    state_id        TEXT          NOT NULL,
    -- 原始证据标识。
    evidence_id     TEXT          NOT NULL,
    -- 登记时间。
    linked_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- 复合主键：重复登记同一条关系只对应一行 —— 登记幂等的物理保障。
    CONSTRAINT pk_agent_platform_mind_state_provenance PRIMARY KEY (state_id, evidence_id)
);

-- 反向查询索引：按证据查它支撑了哪些状态。
-- 没有它，「原始对话被删除后依赖它的状态是否成悬空引用」这条检查就得全表扫。
CREATE INDEX IF NOT EXISTS ix_agent_platform_mind_state_provenance_evidence
    ON agent_platform_mind_state_provenance (evidence_id);
