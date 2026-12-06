package io.github.itaudio.agentplatform.adapter.mindstate.pgvector;

import io.github.itaudio.agentplatform.adapter.vector.PgVectorDialect;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL + pgvector 溯源适配器 —— 溯源端口的<b>生产实现</b>。
 *
 * <p><b>为什么映射是独立的一张表而不是状态表里的一列</b>：
 * 心智状态与情景证据分属两处存储（判断与证据必须分开），
 * 它们之间的关系只能是<b>外键式的映射</b>。
 * 把映射塞进状态记录里，就得让状态存储认识证据存储 ——
 * 两层就此互相认识，「分开存」的收益立刻消失。
 *
 * <p><b>为什么映射必须双向可查</b>：
 * 正向（状态 → 证据）回答「这条判断是从哪句话得出的」，
 * 反向（证据 → 状态）回答「这句原始对话支撑了哪些判断」。
 * 只做单向的映射，悬空引用是必然结果而不是意外 ——
 * 原始对话被删除后，依赖它的状态就会指向一个不存在的事件。
 *
 * <p><b>为什么登记必须幂等</b>：
 * 溯源登记发生在状态提炼流程里，天然可能重试。
 * 重复登记同一条关系不得产生重复条目，也不得因已存在而报错。
 * 主键 {@code (state_id, evidence_id)} 是幂等的<b>物理</b>保障 ——
 * 不依赖应用层先查后写的判断，那类判断在并发下必然出错。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PgVectorProvenanceAdapter implements ProvenancePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_PROVENANCE_PGVECTOR;

    /** 端口标识。 */
    public static final String PORT_ID = ProvenancePort.PORT_ID;

    /** 表名。 */
    public static final String TABLE_NAME = "agent_platform_mind_state_provenance";

    /** 连接工厂 —— 由调用方提供（可能是连接池，也可能是直连）。 */
    private final ConnectionProvider connectionProvider;

    /** 时钟 —— 决定登记时间。 */
    private final Clock clock;

    /** SQL 方言 —— upsert 语句的来源。 */
    private final VectorSqlDialect dialect;

    /**
     * 创建 pgvector 溯源适配器。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorProvenanceAdapter(ConnectionProvider connectionProvider) {
        this(connectionProvider, Clock.systemUTC());
    }

    /**
     * 创建 pgvector 溯源适配器 —— 显式指定时钟。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param clock               时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorProvenanceAdapter(ConnectionProvider connectionProvider, Clock clock) {
        this(connectionProvider, clock, null);
    }

    /**
     * 创建 pgvector 溯源适配器 —— 显式指定 SQL 方言。
     *
     * <p><b>为什么方言是构造参数</b>：
     * 登记语句的写法<b>因数据库而异</b>。
     * 把方言做成参数，同一套「重复登记即幂等」语义
     * 就能在另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上被完整执行。
     *
     * <p>生产方言是 pgvector：传 {@code null} 即采用生产方言。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param clock               时钟；不可为 {@code null}
     * @param dialect             SQL 方言；{@code null} 表示采用生产方言
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorProvenanceAdapter(
            ConnectionProvider connectionProvider,
            Clock clock,
            VectorSqlDialect dialect) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.clock = clock;
        this.dialect = dialect == null ? PgVectorDialect.INSTANCE : dialect;
    }

    @Override
    public void link(String stateId, String evidenceId) {
        String normalizedStateId = requireId(stateId, "状态标识");
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        String sql = dialect.upsertStatement(
                TABLE_NAME,
                "state_id, evidence_id, linked_at",
                "?, ?, ?",
                "state_id, evidence_id",
                "linked_at");
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, normalizedStateId);
            statement.setString(2, normalizedEvidenceId);
            statement.setTimestamp(3, Timestamp.from(Instant.now(clock)));
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("登记溯源关系失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public void unlink(String evidenceId) {
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        String sql = "DELETE FROM " + TABLE_NAME + " WHERE evidence_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, normalizedEvidenceId);
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("解除溯源关系失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<String> evidenceIdsOf(String stateId) {
        String normalizedStateId = requireId(stateId, "状态标识");
        String sql = "SELECT evidence_id FROM " + TABLE_NAME
                + " WHERE state_id = ?"
                + " ORDER BY linked_at, evidence_id";
        return readColumn(sql, normalizedStateId);
    }

    @Override
    public List<String> stateIdsOf(String evidenceId) {
        String normalizedEvidenceId = requireId(evidenceId, "证据标识");
        String sql = "SELECT state_id FROM " + TABLE_NAME
                + " WHERE evidence_id = ?"
                + " ORDER BY linked_at, state_id";
        return readColumn(sql, normalizedEvidenceId);
    }

    /**
     * 读取单列标识清单。
     *
     * @param sql  查询语句（只有一个绑定参数）
     * @param key  绑定参数值
     * @return 标识清单；无命中时返回空列表
     */
    private List<String> readColumn(String sql, String key) {
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<String> values = new ArrayList<>();
                while (resultSet.next()) {
                    values.add(resultSet.getString(1));
                }
                return List.copyOf(values);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询溯源关系失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 校验并规范化标识。
     *
     * @param id          标识
     * @param description 标识的中文描述 —— 用于错误信息
     * @return 规范化后的标识
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    private static String requireId(String id, String description) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(description + "不能为空");
        }
        return id.trim();
    }

    /**
     * 连接工厂 —— 把「怎么拿连接」交给调用方。
     *
     * <p>这样本类不绑定任何连接池技术栈，调用方按自己的基础设施注入即可。
     * 构造签名与既有 pgvector 记忆适配器保持一致，不另造一套。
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
