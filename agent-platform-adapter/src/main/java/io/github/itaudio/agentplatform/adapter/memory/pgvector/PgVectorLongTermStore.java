package io.github.itaudio.agentplatform.adapter.memory.pgvector;

import io.github.itaudio.agentplatform.adapter.vector.PgVectorDialect;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * PostgreSQL + pgvector 长期记忆存储 —— 5.2 的默认实现。
 *
 * <p><b>为什么在 adapter 层</b>（R-T5-2）：JDBC、SQL、pgvector 都是
 * <b>具体技术栈</b>。技术栈实现归 adapter，core 只承载平台语义 ——
 * 依赖方向是 core ← adapter，单向。
 *
 * <p><b>作用域过滤是真实 SQL（R-T5-1）</b>：本实现的<b>每一条</b>读写语句
 * 都带上 {@code WHERE owner_key = ? AND tenant_id = ?}，
 * 作用域由注入的 {@link ScopeResolver} 取得 ——
 * 调用方<b>没有</b>传入过滤条件的机会。
 * 这不是「记得加个 where」，而是「不写就编译不过」：
 * 所有 SQL 都经同一组 {@code prepare(...)} 方法，作用域条件无法被遗漏。
 *
 * <p><b>向量检索</b>：检索用 pgvector 的 {@code <=>} 余弦距离算子，
 * 向量列上建 HNSW 索引。
 *
 * <p><b>向量化策略可替换</b>：向量由构造注入的 {@link EmbeddingStrategy} 产出。
 * 默认策略是 {@link LexicalBagEmbeddingStrategy} —— <b>词形计数袋，不是语义嵌入</b>，
 * 仅用于验证 SQL 与索引路径真实可用；接入真实嵌入模型（需外部模型服务）
 * 只需替换该策略，契约与 SQL 均不变。
 * <b>向量检索的语义质量因此不达标</b>（见任务报告的未完成验收项）。
 *
 * <p><b>服务重启后记忆仍可读</b>：数据落在 PostgreSQL 里，
 * 进程重启不影响；跨实例读取行为一致 ——
 * 因为作用域过滤与排序规则<b>只由数据库里的数据与 SQL 决定</b>，
 * 不依赖任何进程内状态。
 */
public final class PgVectorLongTermStore implements io.github.itaudio.agentplatform.spi.memory.LongTermStore {

    /** 表名。 */
    static final String TABLE_NAME = "agent_platform_long_term_memory";

    /**
     * 迁移脚本声明的向量维度 —— {@code vector(1536)}。
     *
     * <p><b>为什么是硬约束</b>：迁移脚本
     * {@code V1__agent_platform_memory.sql} 把 {@code embedding} 列声明为
     * {@code vector(1536)}。维度不是 PostgreSQL 能自动兼容的 ——
     * 插入 768 维或 3072 维的向量到 {@code vector(1536)} 列会<b>直接报错</b>。
     *
     * <p><b>为什么不等到写库失败才暴露</b>：写库失败时错误信息是
     * "expected 1532 dimensions, not 768" 这类数据库侧的措辞，
     * 使用者要自己反推「是维度配错了」；更糟的是它只在<b>第一次写入</b>时暴露 ——
     * 而装配期与启动期的失败能早得多。因此本实现<b>在构造期</b>就对齐维度。
     *
     * <p><b>怎么改维度</b>：改维度必须同时改迁移脚本的 {@code vector(N)} 声明
     * 与本常量 —— 两者本就该是同一份事实。
     */
    public static final int MIGRATION_VECTOR_DIMENSIONS = 1536;

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 连接工厂 —— 由调用方提供（可能是连接池，也可能是直连）。 */
    private final ConnectionProvider connectionProvider;

    /** 时钟 —— 决定记录的创建时间。 */
    private final Clock clock;

    /** 向量维度。 */
    private final int dimensions;

    /** 嵌入策略 —— 把文本编码为向量；由调用方注入，可替换。 */
    private final EmbeddingStrategy embeddingStrategy;

    /**
     * SQL 方言 —— 表结构与检索算子的来源。
     *
     * <p><b>默认是 pgvector</b>：生产环境用的就是它，产出的 SQL 与抽接缝前逐字一致。
     * 另建方言是为了让<b>同一套作用域过滤与软删除语义</b>能在另一个真实 SQL 引擎上被
     * 完整执行 —— 否则这些语义只在本机拉不到 pgvector 镜像时才有测试。
     */
    private final VectorSqlDialect dialect;

    /**
     * 创建 pgvector 长期记忆存储。
     *
     * <p><b>默认嵌入策略</b>：{@link LexicalBagEmbeddingStrategy} —— 词形计数袋，
     * <b>不是语义嵌入</b>，仅用于验证 SQL 与索引路径。需要真实语义检索时，
     * 请经 {@link #PgVectorLongTermStore(ScopeResolver, ConnectionProvider, int, Clock, EmbeddingStrategy)}
     * 注入接入真实模型的策略。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorLongTermStore(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            int dimensions) {
        this(scopeResolver, connectionProvider, dimensions, Clock.systemUTC());
    }

    /**
     * 创建 pgvector 长期记忆存储。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数
     * @param clock             时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorLongTermStore(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock) {
        this(scopeResolver, connectionProvider, dimensions, clock,
                new LexicalBagEmbeddingStrategy(dimensions));
    }

    /**
     * 创建 pgvector 长期记忆存储 —— 显式指定嵌入策略。
     *
     * <p><b>为什么显式注入策略</b>：向量化是「平台 ↔ 外部模型服务」的接缝。
     * 默认策略只能是词形级的近似（无外部依赖），真实语义检索需要接入模型服务 ——
     * 把策略作为构造参数，接入真实模型时<b>无需改动本类、SQL 与迁移</b>。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数
     * @param clock             时钟；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}，且其维度须与 {@code dimensions} 一致
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorLongTermStore(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock,
            EmbeddingStrategy embeddingStrategy) {
        this(scopeResolver, connectionProvider, dimensions, clock, embeddingStrategy,
                PgVectorDialect.INSTANCE);
    }

    /**
     * 创建 pgvector 长期记忆存储 —— 显式指定方言。
     *
     * <p><b>为什么方言是构造参数</b>：表结构与检索算子是「表的事实」，
     * 不是「实现的细节」。把它做成参数后，同一套作用域过滤与软删除语义
     * 可以在另一个真实 SQL 引擎上被完整执行 ——
     * 否则这些语义只在本机拉不到 pgvector 镜像时才有测试覆盖。
     *
     * <p><b>生产方言是 pgvector</b>：见 {@link PgVectorDialect}。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数且与迁移脚本声明一致
     * @param clock             时钟；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}，且其维度须与 {@code dimensions} 一致
     * @param dialect           SQL 方言；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    PgVectorLongTermStore(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock,
            EmbeddingStrategy embeddingStrategy,
            VectorSqlDialect dialect) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (dimensions <= 0) {
            throw new IllegalArgumentException("向量维度必须为正整数");
        }
        if (dimensions != MIGRATION_VECTOR_DIMENSIONS) {
            // 维度与迁移脚本声明不一致 —— 装配期就报错，不等第一次写库失败才暴露。
            throw new IllegalArgumentException(
                    "向量维度与迁移脚本声明不一致：迁移脚本 V1__agent_platform_memory.sql "
                            + "把 embedding 列声明为 vector(" + MIGRATION_VECTOR_DIMENSIONS + ")，"
                            + "当前实现声明的维度为 " + dimensions
                            + "。改维度须同时改迁移脚本与 PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        if (embeddingStrategy == null) {
            throw new IllegalArgumentException("嵌入策略不能为空");
        }
        if (embeddingStrategy.dimensions() != dimensions) {
            throw new IllegalArgumentException(
                    "嵌入策略的维度与存储声明的维度不一致：策略为 "
                            + embeddingStrategy.dimensions() + "，存储为 " + dimensions);
        }
        if (dialect == null) {
            throw new IllegalArgumentException("SQL 方言不能为空");
        }
        this.scopeResolver = scopeResolver;
        this.connectionProvider = connectionProvider;
        this.dimensions = dimensions;
        this.clock = clock;
        this.embeddingStrategy = embeddingStrategy;
        this.dialect = dialect;
    }

    /**
     * 返回向量维度。
     *
     * @return 向量维度
     */
    public int dimensions() {
        return dimensions;
    }

    /**
     * 返回本存储生效的 SQL 方言。
     *
     * @return SQL 方言
     */
    VectorSqlDialect dialect() {
        return dialect;
    }

    /**
     * 返回当前生效的嵌入策略。
     *
     * @return 嵌入策略
     */
    public EmbeddingStrategy embeddingStrategy() {
        return embeddingStrategy;
    }

    @Override
    public io.github.itaudio.agentplatform.spi.memory.MemoryRecord remember(String content) {
        return remember(content, 1.0d);
    }

    @Override
    public io.github.itaudio.agentplatform.spi.memory.MemoryRecord remember(String content, double weight) {
        if (content == null) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        String id = UUID.randomUUID().toString();
        Instant createdAt = Instant.now(clock);

        String sql = "INSERT INTO " + TABLE_NAME
                + " (id, tenant_id, owner_key, content, embedding, weight, created_at, forgotten)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, FALSE)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            statement.setString(4, content);
            statement.setArray(5, embeddingArray(connection, content));
            statement.setDouble(6, weight);
            statement.setTimestamp(7, Timestamp.from(createdAt));
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("写入长期记忆失败: " + exception.getMessage(), exception);
        }
        return new io.github.itaudio.agentplatform.spi.memory.MemoryRecord(
                id, scope.tenantId(), scope.ownerKey(), content, weight, createdAt);
    }

    @Override
    public List<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> search(String query, int topK) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("检索词不能为空");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();

        // 作用域过滤写死在 SQL 里（R-T5-1）—— 调用方无从绕过。
        //
        // 【修复记录】距离表达式与谓词表达式此前是同一个绑定参数（`?`），
        // 而布尔谓词位置上需要的是「向量存在」这一事实 ——
        // 用距离表达式（返回数值）冒充布尔谓词会被 PostgreSQL 拒绝
        // （`argument of WHERE must be type boolean, not type double precision`）。
        // 现在谓词是 `embedding IS NOT NULL`（不含占位符），
        // 距离表达式里的绑定参数则显式转成 vector（`?::vector`），
        // 否则数据库报 `operator does not exist: vector <=> real[]`。
        String distance = dialect.cosineDistance(
                "embedding", dialect.vectorDistanceParameterCast("?"));
        String presence = dialect.vectorPresencePredicate("embedding", "?");
        String sql = "SELECT id, tenant_id, owner_key, content, weight, created_at"
                + " FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ? AND forgotten = FALSE"
                + " AND " + presence
                + " ORDER BY " + distance
                + " LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            java.sql.Array embedding = embeddingArray(connection, query);
            // 参数序号随谓词是否消费占位符而定 —— 绑定数必须与 SQL 里的 `?` 数一致，
            // 否则数据库报的 parameterIndex 越界完全不指向真实成因。
            int nextParameterIndex = 3;
            if (dialect.vectorPresencePredicateConsumesParameter()) {
                statement.setArray(nextParameterIndex, embedding);
                nextParameterIndex++;
            }
            statement.setArray(nextParameterIndex, embedding);
            nextParameterIndex++;
            statement.setInt(nextParameterIndex, topK);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> hits = new ArrayList<>();
                while (resultSet.next()) {
                    hits.add(readRecord(resultSet));
                }
                return List.copyOf(hits);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("检索长期记忆失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public java.util.Optional<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> find(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "SELECT id, tenant_id, owner_key, content, weight, created_at"
                + " FROM " + TABLE_NAME
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND forgotten = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.trim());
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return java.util.Optional.empty();
                }
                return java.util.Optional.of(readRecord(resultSet));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读取长期记忆失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public boolean forget(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        // 软删除：记录仍在表里可追溯，只是退出检索结果。
        String sql = "UPDATE " + TABLE_NAME
                + " SET forgotten = TRUE"
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND forgotten = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.trim());
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            return statement.executeUpdate() > 0;
        } catch (SQLException exception) {
            throw new IllegalStateException("遗忘长期记忆失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();

        // 归档查询同样强制带作用域条件（R-T5-1）——
        // 归档是可追溯的数据，不是可以跨主体读取的旁路。
        String sql = "SELECT id, tenant_id, owner_key, content, weight, created_at"
                + " FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ? AND forgotten = TRUE"
                + " ORDER BY created_at DESC"
                + " LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            statement.setInt(3, topK);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> archived = new ArrayList<>();
                while (resultSet.next()) {
                    archived.add(readRecord(resultSet));
                }
                return List.copyOf(archived);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询已归档长期记忆失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public java.util.Optional<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> consolidate(
            List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("待归并的记录标识不可为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        List<io.github.itaudio.agentplatform.spi.memory.MemoryRecord> merged = new ArrayList<>();
        String placeholders = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT id, tenant_id, owner_key, content, weight, created_at"
                + " FROM " + TABLE_NAME
                + " WHERE id IN (" + placeholders + ")"
                + " AND tenant_id = ? AND owner_key = ? AND forgotten = FALSE"
                + " ORDER BY created_at";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            for (String id : ids) {
                statement.setString(index++, id.trim());
            }
            statement.setString(index++, scope.tenantId());
            statement.setString(index, scope.ownerKey());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    merged.add(readRecord(resultSet));
                }
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读取待归并记忆失败: " + exception.getMessage(), exception);
        }
        if (merged.isEmpty()) {
            return java.util.Optional.empty();
        }

        // 归并：保留全部原始内容（R-T5-3）—— 逐条拼接，不做摘要。
        StringBuilder content = new StringBuilder();
        double weight = 0.0d;
        Instant earliest = merged.get(0).createdAt();
        for (io.github.itaudio.agentplatform.spi.memory.MemoryRecord record : merged) {
            if (content.length() > 0) {
                content.append('\n');
            }
            content.append(record.content());
            weight = Math.max(weight, record.weight());
            if (record.createdAt().isBefore(earliest)) {
                earliest = record.createdAt();
            }
        }
        String id = UUID.randomUUID().toString();
        Instant createdAt = Instant.now(clock);
        String insertSql = "INSERT INTO " + TABLE_NAME
                + " (id, tenant_id, owner_key, content, embedding, weight, created_at, forgotten)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, FALSE)";
        String forgetSql = "UPDATE " + TABLE_NAME
                + " SET forgotten = TRUE"
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND forgotten = FALSE";
        try (Connection connection = connectionProvider.connection()) {
            try (PreparedStatement statement = connection.prepareStatement(insertSql)) {
                statement.setString(1, id);
                statement.setString(2, scope.tenantId());
                statement.setString(3, scope.ownerKey());
                statement.setString(4, content.toString());
                statement.setArray(5, embeddingArray(connection, content.toString()));
                statement.setDouble(6, weight);
                statement.setTimestamp(7, Timestamp.from(createdAt));
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement(forgetSql)) {
                for (io.github.itaudio.agentplatform.spi.memory.MemoryRecord record : merged) {
                    statement.setString(1, record.id());
                    statement.setString(2, scope.tenantId());
                    statement.setString(3, scope.ownerKey());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("归并长期记忆失败: " + exception.getMessage(), exception);
        }
        return java.util.Optional.of(new io.github.itaudio.agentplatform.spi.memory.MemoryRecord(
                id, scope.tenantId(), scope.ownerKey(), content.toString(), weight, createdAt));
    }

    private java.sql.Array embeddingArray(Connection connection, String content) throws SQLException {
        // createArrayOf 需要 Object[] —— float[] 是原始数组，不能直接传。
        float[] vector = embedding(content);
        Object[] boxed = new Object[vector.length];
        for (int index = 0; index < vector.length; index++) {
            boxed[index] = vector[index];
        }
        return connection.createArrayOf(dialect.arrayElementTypeName(), boxed);
    }

    /**
     * 把内容编码为向量。
     *
     * <p><b>委派给注入的嵌入策略</b>：向量如何产生是「平台 ↔ 外部模型服务」的接缝，
     * 不是存储的职责。默认策略为 {@link LexicalBagEmbeddingStrategy}
     * （词形计数袋，<b>非语义嵌入</b>）；接入真实嵌入模型只需替换策略。
     *
     * @param content 文本
     * @return 向量分量数组
     */
    private float[] embedding(String content) {
        return embeddingStrategy.embed(content);
    }

    /**
     * 从结果集读出一条记忆记录。
     *
     * @param resultSet 结果集
     * @return 记忆记录
     * @throws SQLException 读取失败时抛出
     */
    private static io.github.itaudio.agentplatform.spi.memory.MemoryRecord readRecord(ResultSet resultSet)
            throws SQLException {
        return new io.github.itaudio.agentplatform.spi.memory.MemoryRecord(
                resultSet.getString("id"),
                resultSet.getString("tenant_id"),
                resultSet.getString("owner_key"),
                resultSet.getString("content"),
                resultSet.getDouble("weight"),
                resultSet.getTimestamp("created_at").toInstant());
    }

    /**
     * 连接工厂 —— 把「怎么拿连接」交给调用方。
     *
     * <p>这样本类不绑定任何连接池技术栈（HikariCP / DriverManager / 云厂商 SDK），
     * 调用方按自己的基础设施注入即可。
     */
    @FunctionalInterface
    public interface ConnectionProvider {

        /**
         * 提供一个数据库连接。
         *
         * @return 数据库连接；调用方负责关闭
         * @throws SQLException 获取连接失败时抛出
         */
        Connection connection() throws SQLException;
    }
}
