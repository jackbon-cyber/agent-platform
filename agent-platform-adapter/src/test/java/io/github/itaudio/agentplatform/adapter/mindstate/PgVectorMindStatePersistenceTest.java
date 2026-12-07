package io.github.itaudio.agentplatform.adapter.mindstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.contract.MindStateContract;
import io.github.itaudio.agentplatform.adapter.contract.ProvenanceContract;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorProvenanceAdapter;
import io.github.itaudio.agentplatform.adapter.vector.H2Dialect;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * pgvector 心智状态实现的<b>持久化语义</b>守护 —— 用 H2 跑，<b>始终执行</b>。
 *
 * <p><b>为什么它与集成测试并存</b>：
 * pgvector 专属路径（{@code CREATE EXTENSION vector}、{@code vector(1536)} 原生列类型）
 * 需要 Docker 与镜像 —— 本机拉不到时<b>整类跳过</b>。
 * 而「重复写入必须更新而不是新增副本」「按维度查询必须强制作用域过滤」
 * 「归档必须留痕而不是抹除」这三条是<b>数据正确性</b>要求，
 * 与 pgvector 无关 ——
 * 它们必须在<b>任何机器上都被验证</b>，否则就成了「有测试文件但从未被执行」的缺口。
 *
 * <p><b>为什么能在 H2 上跑</b>：
 * 心智状态的写入 SQL 只涉及 upsert 语法，
 * 它<b>因数据库而异</b>，因而收敛在
 * {@link io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect} 里 ——
 * H2 方言产出与 PostgreSQL 相同的 upsert 语义。
 * 抽象接缝不是为了「测试方便」，
 * 而是因为这件事<b>本来就</b>是数据库方言问题。
 *
 * <p><b>为什么行为断言只写一遍</b>：
 * {@link MindStateContract} 与 {@link ProvenanceContract} 是<b>断言的单一来源</b> ——
 * 内存实现与生产实现跑的是<b>同一组</b>断言。
 * 若本类再手写一份平行断言，两处就会各自演化：
 * 契约改了这里没改（或反过来），
 * 于是「通过契约」与「通过本类」给出不同结论，
 * 守护测试反而成了漂移的来源。
 * 因此本类只做两件事 ——
 * <ol>
 *   <li><b>委托</b>：把生产实现喂进契约套件，跑<b>同一组</b>断言；</li>
 *   <li><b>补数据库层的独有关注</b>：契约断言走的是<b>端口语义</b>，
 *       它看不见「库里到底存了几行」「归档行是否仍物理存在」
 *       「作用域过滤是否真的落在了 WHERE 子句上」。
 *       这些只有直查数据库才能断言，属于本类的独有价值。</li>
 * </ol>
 *
 * <p><b>为什么本类不登记契约验证</b>：
 * 登记声称的是「该实现跑过<b>生产路径</b>的契约」。
 * 本类跑的是 H2 上的持久化语义，生产路径的契约由集成测试在 pgvector 可用时登记。
 */
class PgVectorMindStatePersistenceTest {

    /** H2 数据库连接 URL —— 每个用例一份独立内存库。 */
    private String jdbcUrl;

    /** 作用域解析器 —— 模拟「当前请求上下文」。 */
    private MutableScopeResolver resolver;

    @BeforeEach
    void prepareDatabase() throws SQLException {
        jdbcUrl = "jdbc:h2:mem:mindstate_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        resolver = new MutableScopeResolver("tenant-1", "alice");
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + PgVectorMindStateAdapter.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorMindStateAdapter.TABLE_NAME + " ("
                    + "row_id VARCHAR(256) NOT NULL,"
                    + "id VARCHAR(256) NOT NULL,"
                    + "tenant_id VARCHAR(256) NOT NULL,"
                    + "owner_key VARCHAR(256) NOT NULL,"
                    + "dimension VARCHAR(64) NOT NULL,"
                    + PgVectorMindStateAdapter.VALUE_COLUMN + " VARCHAR(4096) NOT NULL,"
                    + "confidence DOUBLE PRECISION NOT NULL DEFAULT 0.0,"
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "corrected BOOLEAN NOT NULL DEFAULT FALSE,"
                    + "fingerprint VARCHAR(4096) NOT NULL,"
                    + "archived BOOLEAN NOT NULL DEFAULT FALSE,"
                    + PgVectorMindStateAdapter.ACTIVE_KEY_COLUMN + " VARCHAR(512) NULL,"
                    + "CONSTRAINT pk_agent_platform_mind_state PRIMARY KEY (row_id),"
                    + "CONSTRAINT ux_agent_platform_mind_state_active_key UNIQUE ("
                    + PgVectorMindStateAdapter.ACTIVE_KEY_COLUMN + "))");
            statement.execute("DROP TABLE IF EXISTS " + PgVectorProvenanceAdapter.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorProvenanceAdapter.TABLE_NAME + " ("
                    + "state_id VARCHAR(256) NOT NULL,"
                    + "evidence_id VARCHAR(256) NOT NULL,"
                    + "linked_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "CONSTRAINT pk_agent_platform_mind_state_provenance PRIMARY KEY (state_id, evidence_id))");
        }
    }

    @Test
    @DisplayName("生产实现通过心智状态契约的全部断言（H2 语义等价路径）")
    void productionImplementationPassesTheContract() {
        MindStateContract.verify(new MindStateContract.Fixture(newStore(), newStore()));
    }

    @Test
    @DisplayName("生产实现通过溯源契约的全部断言（H2 语义等价路径）")
    void productionImplementationPassesTheProvenanceContract() {
        ProvenanceContract.verify(new ProvenanceContract.Fixture(newProvenanceStore()));
    }

    @Test
    @DisplayName("重复写入同一状态标识在库里只留一行活跃版本 —— upsert 在数据库侧生效")
    void repeatedWriteLeavesOneActiveRowInTheDatabase() throws SQLException {
        MindStatePort store = newStore();
        store.upsert(state(MindStateContract.STATE_ID, MindStateContract.VALUE));
        store.upsert(state(MindStateContract.STATE_ID, MindStateContract.OTHER_VALUE));

        assertThat(countRows(MindStateContract.STATE_ID, true))
                .as("重复写入同一状态标识不得产生活跃副本 —— 副本会让「哪条才是当前的」无从判断")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("按维度查询在数据库侧带作用域与维度过滤 —— 只命中该维度")
    void byDimensionIsFilteredByScopeAndDimensionInTheDatabase() {
        MindStatePort store = newStore();
        store.upsert(state(MindStateContract.STATE_ID,
                MindStateDimension.EMOTION.label(), MindStateContract.VALUE));
        store.upsert(state(MindStateContract.OTHER_STATE_ID,
                MindStateDimension.PREFERENCE.label(), MindStateContract.OTHER_VALUE));

        List<MindStateRecord> found =
                store.byDimension(MindStateDimension.PREFERENCE.label());

        assertThat(found)
                .as("按维度查询不得混入其它维度的状态 —— 分组失效是静默的")
                .extracting(MindStateRecord::dimension)
                .containsOnly(MindStateDimension.PREFERENCE.label());
    }

    @Test
    @DisplayName("作用域隔离在数据库侧强制执行 —— 别的归属主体不受影响")
    void scopeIsolationIsEnforcedByTheDatabase() {
        MindStatePort store = newStore();
        store.upsert(state(MindStateContract.STATE_ID, MindStateContract.VALUE));

        resolver.switchTo("tenant-1", "bob");

        assertThat(store.byDimension(MindStateDimension.EMOTION.label()))
                .as("别的归属主体不得读到本主体的心智状态 —— 它记录的是「对某个人的判断」")
                .isEmpty();
        assertThat(store.find(MindStateContract.STATE_ID))
                .as("按标识读取同样受作用域约束")
                .isEmpty();
    }

    @Test
    @DisplayName("覆写前的旧取值在库里仍物理留存 —— 归档不是删除")
    void overwrittenVersionStaysPhysicallyInTheDatabase() throws SQLException {
        MindStatePort store = newStore();
        store.upsert(state(MindStateContract.STATE_ID, MindStateContract.VALUE));
        store.upsert(state(MindStateContract.STATE_ID, MindStateContract.OTHER_VALUE));

        assertThat(countRows(MindStateContract.STATE_ID, false))
                .as("覆写必须留下归档行 —— 旧版本一旦消失，「当初为什么这么判断」就再也回答不了")
                .isEqualTo(1);
        assertThat(store.archived(10))
                .as("归档版本必须仍可被回查 —— 归档不是删除")
                .extracting(MindStateRecord::value)
                .contains(MindStateContract.VALUE);
    }

    @Test
    @DisplayName("未知维度标签被显式拒绝 —— 不返回空列表冒充「该维度无记录」")
    void unknownDimensionLabelIsRejected() {
        MindStatePort store = newStore();

        assertThatThrownBy(() -> store.byDimension("EMOTION"))
                .as("未知维度标签必须显式失败 —— 空列表与「标签写错了」在调用方眼里长得一模一样")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.byDimension(" "))
                .as("空白维度标签必须显式失败")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 创建一个连到 H2 内存库的心智状态适配器。
     *
     * @return 心智状态适配器
     */
    private MindStatePort newStore() {
        return new PgVectorMindStateAdapter(
                resolver,
                () -> DriverManager.getConnection(jdbcUrl),
                java.time.Clock.systemUTC(),
                H2Dialect.INSTANCE);
    }

    /**
     * 创建一个连到 H2 内存库的溯源适配器。
     *
     * @return 溯源适配器
     */
    private PgVectorProvenanceAdapter newProvenanceStore() {
        return new PgVectorProvenanceAdapter(
                () -> DriverManager.getConnection(jdbcUrl),
                java.time.Clock.systemUTC(),
                H2Dialect.INSTANCE);
    }

    /**
     * 构造一条状态记录。
     *
     * @param id        状态标识
     * @param dimension 维度标签
     * @param value     状态取值
     * @return 状态记录
     */
    private static MindStateRecord state(String id, String dimension, String value) {
        return new MindStateRecord(id, null, null, dimension,
                value, 0.8d, Instant.parse("2026-12-05T00:00:00Z"), false);
    }

    /**
     * 构造一条情绪维度的状态记录。
     *
     * @param id    状态标识
     * @param value 状态取值
     * @return 状态记录
     */
    private static MindStateRecord state(String id, String value) {
        return state(id, MindStateDimension.EMOTION.label(), value);
    }

    /**
     * 统计当前作用域下某个状态标识的行数。
     *
     * <p><b>为什么按归档标记分开统计</b>：
     * 覆写一次状态会留下<b>两行</b> —— 一行归档版本、一行活跃版本。
     * 契约断言只看端口语义（活跃集里只有一份），
     * 而本方法要回答的是<b>物理上存了几行</b> ——
     * 那正是「归档留痕」是否真正落库的证据。
     *
     * @param stateId  状态标识
     * @param archived 是否统计归档行
     * @return 行数
     * @throws SQLException 查询失败时抛出
     */
    private int countRows(String stateId, boolean archived) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT COUNT(*) FROM " + PgVectorMindStateAdapter.TABLE_NAME
                                + " WHERE tenant_id = '" + resolver.currentScope().tenantId()
                                + "' AND owner_key = '" + resolver.currentScope().ownerKey()
                                + "' AND id = '" + stateId
                                + "' AND archived = " + archived)) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    /**
     * 可切换当前作用域的解析器 —— 模拟「当前请求上下文」。
     */
    private static final class MutableScopeResolver implements ScopeResolver {

        /** 当前作用域。 */
        private MemoryScope scope;

        /**
         * 创建解析器。
         *
         * @param tenantId 租户标识；不可为空白
         * @param ownerKey 归属主体标识；不可为空白
         */
        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        /**
         * 切换到新的作用域。
         *
         * @param tenantId 租户标识；不可为空白
         * @param ownerKey 归属主体标识；不可为空白
         */
        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }
}
