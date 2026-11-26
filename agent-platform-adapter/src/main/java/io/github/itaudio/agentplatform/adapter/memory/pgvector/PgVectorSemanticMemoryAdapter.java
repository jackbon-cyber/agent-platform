package io.github.itaudio.agentplatform.adapter.memory.pgvector;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * pgvector 语义记忆适配器 —— 语义记忆存储端口的<b>生产实现</b>。
 *
 * <p><b>为什么委托给 {@link PgVectorLongTermStore} 而不是另写一套 SQL</b>：
 * 语义记忆与通用长期记忆的存取语义完全一致（见
 * {@link SemanticMemoryStorePort} 的类级说明），
 * 而 pgvector 实现里的<b>作用域过滤、软删除、归并不丢信息</b>
 * 三条语义已经过真实 SQL 执行验证。
 * 重写一套 SQL 意味着这三条语义要重新验证一遍 ——
 * 而其中「作用域过滤」是安全边界，
 * 两套 SQL 各写一遍 WHERE 条件的日子，就是越权迟早会漏掉一条的日子。
 *
 * <p><b>本类补上的只有一件事：能力声明</b>。
 * 通用长期记忆端口没有能力维度，
 * 语义记忆端口必须有 ——
 * 因为向量维度必须在装配期与定义要求比对。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 维度取自被委托存储的真实维度（{@code dimensions()}），
 * 而不是另填一个数字 ——
 * 谎报会让装配期的维度校验通过，却与运行期实际写入的向量不一致。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PgVectorSemanticMemoryAdapter implements SemanticMemoryStorePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_SEMANTIC_PGVECTOR;

    /** 端口标识。 */
    public static final String PORT_ID = SemanticMemoryStorePort.PORT_ID;

    /** 被委托的 pgvector 长期记忆存储 —— 存取语义与作用域过滤由它承担。 */
    private final PgVectorLongTermStore delegate;

    /**
     * 创建 pgvector 语义记忆适配器。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数且与迁移脚本声明一致
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorSemanticMemoryAdapter(
            ScopeResolver scopeResolver,
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            int dimensions) {
        this(scopeResolver, connectionProvider, dimensions, Clock.systemUTC());
    }

    /**
     * 创建 pgvector 语义记忆适配器 —— 显式指定时钟。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数且与迁移脚本声明一致
     * @param clock             时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorSemanticMemoryAdapter(
            ScopeResolver scopeResolver,
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock) {
        this(scopeResolver, connectionProvider, dimensions, clock,
                new io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy(dimensions));
    }

    /**
     * 创建 pgvector 语义记忆适配器 —— 显式指定嵌入策略。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数且与迁移脚本声明一致
     * @param clock             时钟；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}，且其维度须与 {@code dimensions} 一致
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorSemanticMemoryAdapter(
            ScopeResolver scopeResolver,
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock,
            EmbeddingStrategy embeddingStrategy) {
        this(scopeResolver, connectionProvider, dimensions, clock, embeddingStrategy, null);
    }

    /**
     * 创建 pgvector 语义记忆适配器 —— 显式指定 SQL 方言。
     *
     * <p><b>为什么方言是构造参数</b>：
     * 表结构与检索算子是「表的事实」，不是「实现的细节」。
     * 把它做成参数后，同一套作用域过滤与软删除语义
     * 可以在另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上被完整执行 ——
     * 否则这些语义只在本机拉不到 pgvector 镜像时才有测试覆盖。
     *
     * <p>生产方言是 pgvector：传 {@code null} 即采用生产方言。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param dimensions        向量维度；必须为正整数且与迁移脚本声明一致
     * @param clock             时钟；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}，且其维度须与 {@code dimensions} 一致
     * @param dialect           SQL 方言；{@code null} 表示采用生产方言
     * @throws IllegalArgumentException 参数非法时抛出
     */
    PgVectorSemanticMemoryAdapter(
            ScopeResolver scopeResolver,
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            int dimensions,
            Clock clock,
            EmbeddingStrategy embeddingStrategy,
            VectorSqlDialect dialect) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        this.delegate = dialect == null
                ? new PgVectorLongTermStore(
                        scopeResolver, connectionProvider, dimensions, clock, embeddingStrategy)
                : new PgVectorLongTermStore(
                        scopeResolver, connectionProvider, dimensions, clock, embeddingStrategy, dialect);
    }

    @Override
    public MemoryRecord remember(String content) {
        return delegate.remember(content);
    }

    @Override
    public MemoryRecord remember(String content, double weight) {
        return delegate.remember(content, weight);
    }

    @Override
    public List<MemoryRecord> search(String query, int topK) {
        return delegate.search(query, topK);
    }

    @Override
    public Optional<MemoryRecord> find(String id) {
        return delegate.find(id);
    }

    @Override
    public boolean forget(String id) {
        return delegate.forget(id);
    }

    @Override
    public List<MemoryRecord> archived(int topK) {
        return delegate.archived(topK);
    }

    @Override
    public Optional<MemoryRecord> consolidate(List<String> ids) {
        return delegate.consolidate(ids);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                PortCapability.VECTOR_DIMENSION, Integer.toString(delegate.dimensions()),
                SUPPORTS_CONSOLIDATION, "true",
                SUPPORTS_DECAY, "false",
                DEGRADED, "false"));
    }
}
