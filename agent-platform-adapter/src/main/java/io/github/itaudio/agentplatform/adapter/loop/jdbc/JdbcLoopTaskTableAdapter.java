package io.github.itaudio.agentplatform.adapter.loop.jdbc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 闭环任务表的 JDBC 实现（PostgreSQL）。
 *
 * <p><b>为什么写入是 INSERT 而不是 UPDATE</b>：
 * 「每次状态变化都必须追加证据，不能覆盖首次失败记录」。
 * 若用 UPDATE 语义，「不覆盖」只能靠约定或数据库触发器保证；
 * 用 INSERT，<b>覆盖在数据模型层面就不可能发生</b>。
 *
 * <p><b>为什么「当前状态」是派生概念</b>：
 * 存储层没有「当前状态」字段 —— 它是「最新一条记录」的查询结果。
 * 这样并发推进不会出现「两个执行者各写各的当前状态」。
 *
 * <p><b>为什么按租户强制过滤</b>：
 * 存储层是最后一道隔离边界 —— 即使上层漏了过滤条件，
 * 这里也不会把别的租户的数据返回出去。
 *
 * <p><b>零技术栈泄露</b>：本类只用 JDBC 标准类型，
 * 不出现任何连接池或厂商驱动类型 ——
 * 连接由 {@link ConnectionProvider} 注入。
 */
public final class JdbcLoopTaskTableAdapter implements LoopTaskTablePort {

    /** 实现标识 —— 装配期按此选定实现。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.LOOP_TASK_TABLE_JDBC;

    /** 端口标识 —— 闭环任务表的可插拔边界标识。 */
    public static final String PORT_ID = LoopTaskTablePort.PORT_ID;

    /** 追加状态记录的语句。 */
    private static final String INSERT_RECORD_SQL = """
            INSERT INTO agent_platform_loop_state_record
                (record_id, task_id, tenant_id, state, role, evidence,
                 collected_by, collected_at, version_binding, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    /** 读取任务轨迹的语句。 */
    private static final String SELECT_TRAJECTORY_SQL = """
            SELECT record_id, task_id, state, role, evidence, collected_by,
                   collected_at, version_binding, occurred_at
            FROM agent_platform_loop_state_record
            WHERE task_id = ? AND tenant_id = ?
            ORDER BY occurred_at ASC, record_id ASC
            """;

    /** 按当前状态查询待办的语句。 */
    private static final String SELECT_PENDING_SQL = """
            SELECT r.task_id
            FROM agent_platform_loop_state_record r
            INNER JOIN (
                SELECT task_id, MAX(occurred_at) AS latest_at
                FROM agent_platform_loop_state_record
                WHERE tenant_id = ?
                GROUP BY task_id
            ) latest
              ON r.task_id = latest.task_id AND r.occurred_at = latest.latest_at
            WHERE r.tenant_id = ?
              AND (? IS NULL OR r.state = ?)
              AND (? IS NULL OR r.role = ?)
            ORDER BY r.task_id
            """;

    /** 读取版本绑定的语句。 */
    private static final String SELECT_VERSION_SQL = """
            SELECT code_commit, target_build, deployed_build, verify_env
            FROM agent_platform_loop_version_binding
            WHERE task_id = ? AND tenant_id = ?
            """;

    /** 默认租户标识 —— 本期单租户。 */
    private static final String DEFAULT_TENANT_ID = "default";

    /** 任务项表名。 */
    private static final String TASK_TABLE_NAME = "agent_platform_loop_task";

    /** 状态记录表名。 */
    private static final String RECORD_TABLE_NAME = "agent_platform_loop_state_record";

    /** 版本绑定表名。 */
    private static final String VERSION_TABLE_NAME = "agent_platform_loop_version_binding";

    /**
     * JSON 编解码器 —— 证据包与版本绑定的存储格式。
     *
     * <p><b>为什么是静态单例</b>：{@link ObjectMapper} 线程安全且构造开销不小，
     * 每条记录新建一个会让持久化路径上的分配显著增加。
     */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 连接提供者。
     */
    private final ConnectionProvider connectionProvider;

    /**
     * 租户标识。
     */
    private final String tenantId;

    /**
     * SQL 方言。
     *
     * <p><b>为什么方言是构造参数</b>：
     * 表结构与冲突处理语法是「表的事实」，不是「实现的细节」。
     * 把它做成参数后，同一套持久化语义
     * （追加式记录、当前状态派生、版本绑定可更新）可以在另一个真实 SQL 引擎上
     * 被完整执行 —— 否则这些语义只在本机拉不到 PostgreSQL 镜像时才有测试覆盖。
     */
    private final LoopTaskTableSqlDialect dialect;

    /**
     * 以默认租户与 PostgreSQL 方言构造适配器。
     *
     * @param connectionProvider 连接提供者；不可为 {@code null}
     */
    public JdbcLoopTaskTableAdapter(ConnectionProvider connectionProvider) {
        this(connectionProvider, DEFAULT_TENANT_ID);
    }

    /**
     * 以指定租户构造适配器 —— 生产实现。
     *
     * @param connectionProvider 连接提供者；不可为 {@code null}
     * @param tenantId           租户标识；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public JdbcLoopTaskTableAdapter(ConnectionProvider connectionProvider, String tenantId) {
        this(connectionProvider, tenantId, LoopTaskTableSqlDialect.PostgreSql.INSTANCE);
    }

    /**
     * 以指定租户与方言构造适配器。
     *
     * @param connectionProvider 连接提供者；不可为 {@code null}
     * @param tenantId           租户标识；不可为空白
     * @param dialect            SQL 方言；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public JdbcLoopTaskTableAdapter(ConnectionProvider connectionProvider, String tenantId,
                                    LoopTaskTableSqlDialect dialect) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接提供者不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("SQL 方言不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.tenantId = tenantId.trim();
        this.dialect = dialect;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(PortCapability.DEGRADED, "false"));
    }

    @Override
    public void appendStateRecord(String taskId, LoopStateRecord record) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (record == null) {
            throw new IllegalArgumentException("状态记录不能为空");
        }
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException(
                        "任务表连接提供者返回了 null 连接，任务项: " + taskId);
            }
            ensureTaskExists(connection, taskId.trim());
            try (PreparedStatement statement = connection.prepareStatement(INSERT_RECORD_SQL)) {
                statement.setString(1, record.recordId());
                statement.setString(2, taskId.trim());
                statement.setString(3, tenantId);
                statement.setString(4, record.state().id());
                statement.setString(5, record.role().id());
                statement.setString(6, encodeEvidence(record.evidence()));
                statement.setString(7, record.evidence().collectedBy());
                statement.setTimestamp(8, Timestamp.from(record.evidence().collectedAt()));
                statement.setString(9, encodeVersion(record.versionBinding()));
                statement.setTimestamp(10, Timestamp.from(record.occurredAt()));
                statement.executeUpdate();
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "任务项 " + taskId + " 追加状态记录失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<LoopStateRecord> trajectory(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        List<LoopStateRecord> records = new ArrayList<>();
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException(
                        "任务表连接提供者返回了 null 连接，任务项: " + taskId);
            }
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TRAJECTORY_SQL)) {
                statement.setString(1, taskId.trim());
                statement.setString(2, tenantId);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        records.add(readRecord(resultSet));
                    }
                }
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "任务项 " + taskId + " 读取状态轨迹失败: " + exception.getMessage(), exception);
        }
        return List.copyOf(records);
    }

    @Override
    public LoopStateRecord currentState(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException(
                        "任务表连接提供者返回了 null 连接，任务项: " + taskId);
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    dialect.selectCurrentState(RECORD_TABLE_NAME))) {
                statement.setString(1, taskId.trim());
                statement.setString(2, tenantId);
                try (ResultSet resultSet = statement.executeQuery()) {
                    return resultSet.next() ? readRecord(resultSet) : null;
                }
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "任务项 " + taskId + " 读取当前状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<String> findTasks(LoopState state, LoopRole role) {
        List<String> taskIds = new ArrayList<>();
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException("任务表连接提供者返回了 null 连接");
            }
            try (PreparedStatement statement = connection.prepareStatement(SELECT_PENDING_SQL)) {
                statement.setString(1, tenantId);
                statement.setString(2, tenantId);
                statement.setString(3, state == null ? null : state.id());
                statement.setString(4, state == null ? null : state.id());
                statement.setString(5, role == null ? null : role.id());
                statement.setString(6, role == null ? null : role.id());
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        taskIds.add(resultSet.getString("task_id"));
                    }
                }
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "按状态 " + (state == null ? "不限" : state.id()) + " 查询待办失败: "
                            + exception.getMessage(), exception);
        }
        return List.copyOf(taskIds);
    }

    @Override
    public void bindVersion(String taskId, VersionBinding binding) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (binding == null) {
            throw new IllegalArgumentException("版本绑定不能为空");
        }
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException(
                        "任务表连接提供者返回了 null 连接，任务项: " + taskId);
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    dialect.upsertVersionBinding(VERSION_TABLE_NAME))) {
                statement.setString(1, taskId.trim());
                statement.setString(2, tenantId);
                statement.setString(3, binding.codeCommit());
                statement.setString(4, binding.targetBuild());
                statement.setString(5, binding.deployedBuild());
                statement.setString(6, binding.verifyEnvironment());
                statement.setTimestamp(7, Timestamp.from(Instant.now()));
                statement.executeUpdate();
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "任务项 " + taskId + " 写入版本绑定失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public VersionBinding versionBinding(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new LoopTaskTableException(
                        "任务表连接提供者返回了 null 连接，任务项: " + taskId);
            }
            try (PreparedStatement statement = connection.prepareStatement(SELECT_VERSION_SQL)) {
                statement.setString(1, taskId.trim());
                statement.setString(2, tenantId);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        return null;
                    }
                    return new VersionBinding(
                            resultSet.getString("code_commit"),
                            resultSet.getString("target_build"),
                            resultSet.getString("deployed_build"),
                            resultSet.getString("verify_env"));
                }
            }
        } catch (SQLException exception) {
            throw new LoopTaskTableException(
                    "任务项 " + taskId + " 读取版本绑定失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 确保任务项行存在。
     *
     * <p><b>为什么需要这一步</b>：
     * 状态记录对任务项有外键约束，而任务项通常由「提单」环节创建。
     * 但提单可能发生在 Git 平台上（提单是 Git 平台的动作，不是任务表的动作），
     * 因此任务表侧不能假设任务项已存在 ——
     * 否则首次追加状态记录会因外键 violation 而失败。
     *
     * <p><b>用 {@code ON CONFLICT DO NOTHING} 而不是先查后写</b>：
     * 「先查后写」在并发下有竞态 —— 两个执行者都可能查到「不存在」，
     * 然后都去插入。交给数据库的唯一约束裁决更可靠。
     *
     * @param connection 连接；不可为 {@code null}
     * @param taskId     任务项标识；不可为空白
     * @throws SQLException 写入失败时抛出
     */
    private void ensureTaskExists(Connection connection, String taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                dialect.ensureTaskExists(TASK_TABLE_NAME))) {
            statement.setString(1, taskId);
            statement.setString(2, tenantId);
            statement.setString(3, taskId);
            statement.setTimestamp(4, Timestamp.from(Instant.now()));
            statement.executeUpdate();
        }
    }

    /**
     * 从结果集读出一条状态记录。
     *
     * @param resultSet 结果集；不可为 {@code null}
     * @return 状态记录
     * @throws SQLException 读取失败时抛出
     */
    private static LoopStateRecord readRecord(ResultSet resultSet) throws SQLException {
        Timestamp occurredAt = resultSet.getTimestamp("occurred_at");
        Timestamp collectedAt = resultSet.getTimestamp("collected_at");
        return new LoopStateRecord(
                resultSet.getString("record_id"),
                resultSet.getString("task_id"),
                LoopState.fromId(resultSet.getString("state")),
                LoopRole.fromId(resultSet.getString("role")),
                decodeEvidence(resultSet.getString("evidence"),
                        resultSet.getString("collected_by"),
                        collectedAt == null ? Instant.now() : collectedAt.toInstant()),
                decodeVersion(resultSet.getString("version_binding")),
                occurredAt == null ? Instant.now() : occurredAt.toInstant());
    }

    /**
     * 把证据包编码为 JSON 文本。
     *
     * <p><b>为什么用 Jackson 而不是手写拼接</b>：
     * 证据字段的值是<b>任意用户输入</b> —— 失败步骤描述、页面报错信息。
     * 手写 JSON 拼接必须自己处理引号、反斜杠、换行、Unicode 转义，
     * 漏掉任何一条都会产出<b>无法被解析的 JSON</b>，
     * 而症状是「读回来时字段莫名其妙少了一个」——
     * 极难定位。
     * Jackson 把这件事做对了，且本模块已有该依赖。
     *
     * @param evidence 证据包；不可为 {@code null}
     * @return JSON 文本
     */
    private static String encodeEvidence(EvidenceBundle evidence) {
        try {
            return JSON.writeValueAsString(evidence.fields());
        } catch (JsonProcessingException exception) {
            throw new LoopTaskTableException(
                    "证据包序列化失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把 JSON 文本解码为证据包。
     *
     * @param json         JSON 文本；不可为 {@code null}
     * @param collectedBy  采集方标识
     * @param collectedAt  采集时间
     * @return 证据包
     */
    @SuppressWarnings("unchecked")
    private static EvidenceBundle decodeEvidence(String json, String collectedBy, Instant collectedAt) {
        Map<String, String> fields = new LinkedHashMap<>();
        String trimmed = json == null ? "" : json.trim();
        if (!trimmed.isEmpty()) {
            try {
                Map<String, Object> parsed = JSON.readValue(trimmed, Map.class);
                for (Map.Entry<String, Object> entry : parsed.entrySet()) {
                    Object value = entry.getValue();
                    fields.put(entry.getKey(), value == null ? "" : String.valueOf(value));
                }
            } catch (JsonProcessingException exception) {
                // 读不出字段不是「读不到记录」—— 记录本身存在，证据才是问题。
                // 因此这里如实抛出，让调用方知道「证据已损坏」，而不是悄悄给一份空证据。
                throw new LoopTaskTableException(
                        "证据包反序列化失败，证据内容可能已损坏: " + exception.getMessage(), exception);
            }
        }
        return EvidenceBundle.of(collectedBy, collectedAt).withAll(fields);
    }

    /**
     * 把版本绑定编码为 JSON 文本。
     *
     * @param binding 版本绑定；不可为 {@code null}
     * @return JSON 文本
     */
    private static String encodeVersion(VersionBinding binding) {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("codeCommit", nullToEmpty(binding.codeCommit()));
        payload.put("targetBuild", nullToEmpty(binding.targetBuild()));
        payload.put("deployedBuild", nullToEmpty(binding.deployedBuild()));
        payload.put("verifyEnvironment", nullToEmpty(binding.verifyEnvironment()));
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new LoopTaskTableException(
                    "版本绑定序列化失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把 JSON 文本解码为版本绑定。
     *
     * @param json JSON 文本；不可为 {@code null}
     * @return 版本绑定
     */
    private static VersionBinding decodeVersion(String json) {
        String trimmed = json == null ? "" : json.trim();
        if (trimmed.isEmpty()) {
            return new VersionBinding(null, null, null, null);
        }
        try {
            Map<String, Object> parsed = JSON.readValue(trimmed, Map.class);
            return new VersionBinding(
                    stringOrNull(parsed.get("codeCommit")),
                    stringOrNull(parsed.get("targetBuild")),
                    stringOrNull(parsed.get("deployedBuild")),
                    stringOrNull(parsed.get("verifyEnvironment")));
        } catch (JsonProcessingException exception) {
            throw new LoopTaskTableException(
                    "版本绑定反序列化失败，绑定内容可能已损坏: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把对象值转成字符串。
     *
     * @param value 对象值；可为 {@code null}
     * @return 字符串；{@code null} 值转为 {@code null}
     */
    private static String stringOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isEmpty() ? null : text;
    }

    /**
     * 把 {@code null} 转为空串。
     *
     * @param value 原始值
     * @return 空串或原值
     */
    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * JDBC 连接提供者 —— 让部署侧注入连接（及驱动）。
     *
     * <p><b>为什么是接口</b>：本类不自己打开连接 ——
     * 连接池、事务边界与凭据管理都是部署侧的事。
     * 把它做成接口后，本类不绑定任何连接池技术栈。
     */
    public interface ConnectionProvider {

        /**
         * 取得一个 JDBC 连接。
         *
         * @return 连接；不可为 {@code null}
         * @throws SQLException 取得连接失败时抛出
         */
        Connection connection() throws SQLException;
    }
}
