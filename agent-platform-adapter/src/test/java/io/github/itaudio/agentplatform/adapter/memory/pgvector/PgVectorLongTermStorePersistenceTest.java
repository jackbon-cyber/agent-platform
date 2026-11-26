package io.github.itaudio.agentplatform.adapter.memory.pgvector;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.vector.H2Dialect;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 长期记忆的<b>持久化语义</b>守护（tasks.md 5.2）—— 在真实 SQL 引擎上<b>始终执行</b>。
 *
 * <p><b>为什么有这一个测试类</b>：此前这 6 条语义只存在于
 * {@code PgVectorLongTermStoreIntegrationTest} 里，而该测试类依赖
 * {@code pgvector/postgres} 镜像 —— 本机 Docker 拉不到，<b>整类 6 项全部跳过</b>。
 * 结果「服务重启后记忆仍可读」「跨实例读取行为一致」这两条验收句
 * <b>实际从未被验证过</b>，却因为「有测试文件、报告显示 Skipped」而看不出缺口。
 *
 * <p><b>本测试覆盖什么</b>：与 pgvector <b>无关</b>的持久化语义 ——
 * 作用域过滤在数据库侧强制执行、服务重启后记忆仍可读、跨实例读取行为一致、
 * 遗忘是软删除、归并保留全部原始内容。它们由「真实数据库 + 真实 SQL」承载，
 * <b>任何机器上都会真正执行</b>。
 *
 * <p><b>本测试不覆盖什么（明确标注，不伪装成已验证）</b>：
 * <ul>
 *   <li>pgvector 的 {@code <=>} 余弦距离算子；</li>
 *   <li>HNSW 余弦距离向量索引；</li>
 *   <li>{@code CREATE EXTENSION vector} 与 {@code vector(1536)} 原生列类型。</li>
 * </ul>
 * 上述三项由 {@code PgVectorLongTermStoreSqlTest}（SQL 结构守护，13 项，始终执行）
 * 与 {@code PgVectorLongTermStoreIntegrationTest}（有 pgvector 环境时执行）
 * 覆盖。本类用 H2 的 {@code REAL ARRAY} + {@code cosine_distance} 函数作为等价替代。
 */
class PgVectorLongTermStorePersistenceTest {

    /** 向量维度 —— 与迁移脚本的 {@code vector(1536)} 一致。 */
    private static final int DIMENSIONS = PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS;

    /** 数据库连接 URL —— 每个测试用独立的库，避免用例之间互相污染。 */
    private String jdbcUrl;

    /** 可切换当前作用域的解析器。 */
    private MutableScopeResolver resolver;

    @BeforeEach
    void prepareDatabase() throws SQLException {
        // 独立的内存库：每个用例一份，确保「重建 store」真的是面对同一份持久化数据。
        jdbcUrl = "jdbc:h2:mem:memory_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement()) {
            // 余弦距离函数：H2 没有 pgvector 的 <=> 算子，用同名语义的函数替代。
            statement.execute("CREATE ALIAS IF NOT EXISTS "
                    + H2Dialect.COSINE_DISTANCE_FUNCTION
                    + " FOR \"io.github.itaudio.agentplatform.adapter.memory.pgvector."
                    + "H2DialectTestSupport.cosineDistance\"");
            statement.execute("DROP TABLE IF EXISTS " + PgVectorLongTermStore.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorLongTermStore.TABLE_NAME + " ("
                    + "id VARCHAR(64) NOT NULL PRIMARY KEY, "
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "owner_key VARCHAR(128) NOT NULL, "
                    + "content VARCHAR(4096) NOT NULL, "
                    + "embedding REAL ARRAY NOT NULL, "
                    + "weight DOUBLE PRECISION NOT NULL DEFAULT 1.0, "
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "forgotten BOOLEAN NOT NULL DEFAULT FALSE)");
            statement.execute("CREATE INDEX ix_memory_scope ON "
                    + PgVectorLongTermStore.TABLE_NAME + " (tenant_id, owner_key)");
        }
        resolver = new MutableScopeResolver("tenant-1", "alice");
    }

    @Test
    @DisplayName("5.2 写入的记忆可被检索回")
    void rememberedContentIsSearchable() {
        PgVectorLongTermStore store = newStore(resolver);

        store.remember("项目 Alpha 使用 PostgreSQL 存储长期记忆");

        List<MemoryRecord> hits = store.search("PostgreSQL", 10);

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).content()).contains("PostgreSQL");
    }

    @Test
    @DisplayName("5.2 作用域过滤在数据库侧强制执行 —— 跨主体读不到")
    void scopeFilterIsEnforcedByTheDatabase() {
        PgVectorLongTermStore store = newStore(resolver);
        store.remember("alice 的私密记忆");
        resolver.switchTo("tenant-1", "bob");
        store.remember("bob 的记忆");

        List<MemoryRecord> hits = store.search("记忆", 10);

        assertThat(hits)
                .as("跨主体的记录必须被 WHERE owner_key = ? AND tenant_id = ? 拦下")
                .isNotEmpty()
                .allMatch(record -> "bob".equals(record.ownerKey()));
    }

    @Test
    @DisplayName("5.2 跨租户也读不到 —— 作用域过滤是二维的")
    void scopeFilterIsEnforcedAcrossTenants() {
        PgVectorLongTermStore store = newStore(resolver);
        store.remember("租户一的记忆");
        resolver.switchTo("tenant-2", "alice");
        store.remember("租户二的记忆");

        List<MemoryRecord> hits = store.search("记忆", 10);

        assertThat(hits)
                .as("同 ownerKey 不同 tenantId 同样不可见")
                .isNotEmpty()
                .allMatch(record -> "tenant-2".equals(record.tenantId()));
    }

    @Test
    @DisplayName("5.2 服务重启后记忆仍可读 —— 数据落在数据库里，不在进程内")
    void memorySurvivesStoreRecreation() {
        newStore(resolver).remember("重启前写入的记忆");

        // 重建 store 实例 —— 模拟进程重启。
        PgVectorLongTermStore afterRestart = newStore(resolver);

        assertThat(afterRestart.search("重启前", 10))
                .as("重建实例后仍能读到 —— 数据在数据库里，不在进程内")
                .isNotEmpty()
                .extracting(MemoryRecord::content)
                .contains("重启前写入的记忆");
    }

    @Test
    @DisplayName("5.2 跨实例读取行为一致 —— 两个实例看到同一份数据")
    void twoInstancesSeeTheSameData() {
        PgVectorLongTermStore first = newStore(resolver);
        first.remember("跨实例共享的记忆");

        PgVectorLongTermStore second = newStore(resolver);

        assertThat(second.search("跨实例共享", 10))
                .as("另一个实例读到的内容与写入方一致")
                .extracting(MemoryRecord::content)
                .contains("跨实例共享的记忆");
    }

    @Test
    @DisplayName("5.2 遗忘是软删除 —— 记录仍可追溯")
    void forgetIsSoftDelete() throws SQLException {
        PgVectorLongTermStore store = newStore(resolver);
        MemoryRecord record = store.remember("待遗忘的记忆");

        assertThat(store.forget(record.id())).isTrue();

        assertThat(store.find(record.id()))
                .as("遗忘后不再出现在读取结果中")
                .isEmpty();
        assertThat(rowCount())
                .as("记录仍在表里 —— 归档可追溯")
                .isGreaterThan(0);
        assertThat(store.archived(10))
                .as("归档记录可被查出")
                .extracting(MemoryRecord::content)
                .contains("待遗忘的记忆");
    }

    @Test
    @DisplayName("5.2 归并保留全部原始内容")
    void consolidatePreservesAllOriginalContent() {
        PgVectorLongTermStore store = newStore(resolver);
        MemoryRecord first = store.remember("第一段：需求评审");
        MemoryRecord second = store.remember("第二段：技术方案");

        MemoryRecord merged = store.consolidate(List.of(first.id(), second.id())).orElseThrow();

        assertThat(merged.content())
                .contains("第一段：需求评审")
                .contains("第二段：技术方案");
        assertThat(store.find(first.id()))
                .as("被归并替代的原记录退出活跃集但仍可追溯")
                .isEmpty();
        assertThat(store.archived(10))
                .as("被归并替代的原记录进入归档区")
                .extracting(MemoryRecord::content)
                .contains("第一段：需求评审", "第二段：技术方案");
    }

    /** 创建一个 pgvector 存储实例 —— 用 H2 方言跑在真实 SQL 引擎上。 */
    private PgVectorLongTermStore newStore(ScopeResolver scopeResolver) {
        return new PgVectorLongTermStore(
                scopeResolver,
                () -> DriverManager.getConnection(jdbcUrl),
                DIMENSIONS,
                java.time.Clock.systemUTC(),
                new LexicalBagEmbeddingStrategy(DIMENSIONS),
                H2Dialect.INSTANCE);
    }

    /** 统计表中的行数。 */
    private long rowCount() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement();
                var resultSet = statement.executeQuery(
                        "SELECT count(*) FROM " + PgVectorLongTermStore.TABLE_NAME)) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    /** 可切换当前作用域的解析器。 */
    private static final class MutableScopeResolver implements ScopeResolver {
        private MemoryScope scope;

        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }
}
