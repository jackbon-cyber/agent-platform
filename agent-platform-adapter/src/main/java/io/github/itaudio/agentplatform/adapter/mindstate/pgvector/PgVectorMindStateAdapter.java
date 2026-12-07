package io.github.itaudio.agentplatform.adapter.mindstate.pgvector;

import io.github.itaudio.agentplatform.adapter.mindstate.MindStateFingerprint;
import io.github.itaudio.agentplatform.adapter.vector.PgVectorDialect;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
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
import java.util.Optional;

/**
 * PostgreSQL + pgvector 心智状态适配器 —— 心智状态存储端口的<b>生产实现</b>。
 *
 * <p><b>为什么状态表不用向量列</b>：
 * 心智状态是<b>结构化的推断</b>（维度 + 取值 + 置信度），
 * 检索方式是「按维度取当前活跃状态」，
 * 不是「按语义相似度找最像的几条」——
 * 语义相似检索是情景记忆那一层的事。
 * 因此本表只有结构化列，没有 {@code embedding} 列，
 * 也因此本实现<b>不声明</b>向量维度。
 *
 * <p><b>作用域过滤是真实 SQL</b>：
 * 本实现的<b>每一条</b>读写语句都带上
 * {@code WHERE tenant_id = ? AND owner_key = ?}，
 * 作用域由注入的 {@link ScopeResolver} 取得 ——
 * 调用方<b>没有</b>传入过滤条件的机会。
 * 心智状态记的是「对某个人的判断」，
 * 它一旦跨用户可见就是隐私事故，所以这条纪律在本层比在别的层更不可让步。
 *
 * <p><b>「覆盖加归档」在数据库侧如何成立</b>：
 * 覆写前的旧取值必须<b>留痕</b>而不是被抹掉 ——
 * 否则「当初为什么这么判断」再也回答不了。
 * 本实现用 {@code archived} 标记把旧版本移出活跃集，
 * 与长期记忆的 {@code forgotten} 软删除是同一套思路：
 * 内容仍在表里可追溯，只是退出活跃查询。
 *
 * <p><b>为什么表里有一个代理键 {@code row_id}</b>：
 * 覆写一次状态要<b>同时保留两个版本</b> ——
 * 旧的归档版本与新的活跃版本。
 * 若主键直接用逻辑状态标识，两者无法共存于同一行，
 * 于是「先归档旧版本再写入新版本」只能退化为<b>原地覆盖</b>，
 * 旧取值就此消失 —— 「归档不是删除」随之落空。
 * 引入代理键后，同一逻辑标识的多个版本各占一行，
 * 由 {@code archived} 标记区分活跃与归档。
 *
 * <p><b>为什么「一个逻辑标识只有一个活跃版本」由 {@code active_key} 强制</b>：
 * upsert 的冲突键必须是<b>确定性</b>的 ——
 * 用随机生成的代理键做冲突键，它<b>永远不可能冲突</b>，
 * upsert 于是退化成普通插入，
 * 而两个并发写者会同时观察到「没有活跃行」，
 * 各自插入一条活跃行 —— 同一逻辑状态出现<b>两个活跃版本</b>。
 * 于是「此刻生效的判断是哪一条」就无从回答。
 * <p>{@code active_key} 列在活跃行上填「作用域 + 逻辑标识」、
 * 在归档行上填 {@code NULL}，配合唯一约束：
 * <ul>
 *   <li>活跃版本<b>只能有一行</b> —— 第二个并发写者会命中唯一约束
 *       而<b>更新</b>而不是插入副本；</li>
 *   <li>归档历史<b>可以有多行</b> —— SQL 标准下唯一约束视多个
 *       {@code NULL} 为互不相等。</li>
 * </ul>
 * 冲突键因此是确定性的：同一个逻辑标识永远映射到同一个 {@code active_key}。
 *
 * <p><b>为什么语义指纹用 U+001F 而不是 NUL</b>：
 * 指纹会被写进 {@code TEXT} 列，而 PostgreSQL <b>不能存储 NUL 字节</b> ——
 * 写入直接报 {@code invalid byte sequence for encoding "UTF8": 0x00}，
 * 于是每一次 upsert 都失败。
 * H2 容忍 {@code VARCHAR} 里的 NUL 字节，会把这个问题<b>完全掩盖</b> ——
 * 契约与持久化测试全绿，生产路径却完全不可用。
 * 指纹算法因此收敛到共享的 {@link MindStateFingerprint}，
 * 由两个实现<b>共用同一份</b> —— 否则它们会算出不同的指纹，
 * 「重复提炼即更新」这条幂等要求会在其中一个实现上悄悄失效。
 *
 * <p><b>为什么 upsert 语句来自方言</b>：
 * 「重复写入即更新」的写法<b>因数据库而异</b> ——
 * PostgreSQL 用 {@code ON CONFLICT ... DO UPDATE}，
 * H2 用 {@code MERGE INTO ... KEY (...)}。
 * 抽成 {@link VectorSqlDialect} 后，
 * 同一套作用域过滤与归档语义能在另一个真实 SQL 引擎（H2）上被完整执行 ——
 * 否则这些语义只在本机拉不到 pgvector 镜像时才有测试覆盖。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PgVectorMindStateAdapter implements MindStatePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_MINDSTATE_PGVECTOR;

    /** 端口标识。 */
    public static final String PORT_ID = MindStatePort.PORT_ID;

    /** 表名。 */
    public static final String TABLE_NAME = "agent_platform_mind_state";

    /**
     * 状态取值列名。
     *
     * <p><b>为什么不叫 {@code value}</b>：
     * {@code VALUE} 是 SQL 标准保留字 ——
     * H2 与 PostgreSQL 都把它当关键字处理，
     * 作为裸标识符会让建表与查询语句直接语法报错。
     * 列名只是<b>存储侧</b>的叫法，契约层的取值字段仍叫 {@code value}。
     */
    public static final String VALUE_COLUMN = "state_value";

    /**
     * 活跃键列名 —— 唯一标识「某个逻辑状态标识的活跃版本」的那一行。
     *
     * <p><b>为什么用可空列而不是部分唯一索引</b>：
     * 「部分唯一索引」（{@code WHERE archived = FALSE}）是 PostgreSQL 的写法，
     * H2 不支持 —— 而本表必须在另一个真实 SQL 引擎上被完整执行，
     * 否则这些语义只在本机拉不到 pgvector 镜像时才有覆盖。
     * 活跃行填值、归档行填 {@code NULL}，
     * 配合普通唯一约束，两种引擎行为一致。
     */
    public static final String ACTIVE_KEY_COLUMN = "active_key";

    /** 活跃键各段之间的分隔符 —— 与指纹分隔符同源，避免两处各写一个字面量。 */
    private static final char ACTIVE_KEY_SEPARATOR = MindStateFingerprint.SEPARATOR;

    /** 全部列名 —— 供查询语句复用，避免同一份列清单散落在多处而漂移。 */
    private static final String SELECT_COLUMNS =
            "id, tenant_id, owner_key, dimension, " + VALUE_COLUMN
                    + ", confidence, created_at, corrected";

    /** 物理行标识前缀 —— 让代理键在日志与调试时一眼可辨。 */
    private static final String ROW_ID_PREFIX = "row-";

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 连接工厂 —— 由调用方提供（可能是连接池，也可能是直连）。 */
    private final ConnectionProvider connectionProvider;

    /** 时钟 —— 决定新写入状态的创建时间。 */
    private final Clock clock;

    /** SQL 方言 —— upsert 语句的来源。 */
    private final VectorSqlDialect dialect;

    /**
     * 创建 pgvector 心智状态适配器。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorMindStateAdapter(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider) {
        this(scopeResolver, connectionProvider, Clock.systemUTC());
    }

    /**
     * 创建 pgvector 心智状态适配器 —— 显式指定时钟。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param clock             时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorMindStateAdapter(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            Clock clock) {
        this(scopeResolver, connectionProvider, clock, null);
    }

    /**
     * 创建 pgvector 心智状态适配器 —— 显式指定 SQL 方言。
     *
     * <p><b>为什么方言是构造参数</b>：
     * upsert 语句的写法<b>因数据库而异</b>。
     * 把方言做成参数，同一套「覆盖加归档」与作用域过滤语义
     * 就能在另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上被完整执行 ——
     * 而不必等 pgvector 环境可用时才第一次被执行。
     *
     * <p>生产方言是 pgvector：传 {@code null} 即采用生产方言。
     *
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param clock             时钟；不可为 {@code null}
     * @param dialect           SQL 方言；{@code null} 表示采用生产方言
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorMindStateAdapter(
            ScopeResolver scopeResolver,
            ConnectionProvider connectionProvider,
            Clock clock,
            VectorSqlDialect dialect) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.scopeResolver = scopeResolver;
        this.connectionProvider = connectionProvider;
        this.clock = clock;
        this.dialect = dialect == null ? PgVectorDialect.INSTANCE : dialect;
    }

    @Override
    public MindStateRecord upsert(MindStateRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("心智状态记录不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        String fingerprint = MindStateFingerprint.of(record.dimension(), record.value());
        String targetId = resolveTargetId(scope, record.id(), fingerprint);

        // 旧版本先归档再写入新版本 —— 归档不是删除：
        // 「当初为什么这么判断」必须仍可回查，否则纠正与审计都失去依据。
        // 归档只改标记、保留内容；新版本另起一行，两者同时存在。
        archivePreviousVersion(scope, targetId);

        MindStateRecord stored = new MindStateRecord(
                targetId,
                scope.tenantId(),
                scope.ownerKey(),
                record.dimension(),
                record.value(),
                record.confidence(),
                record.createdAt(),
                record.corrected());
        writeActiveState(stored, fingerprint);
        return stored;
    }

    @Override
    public List<MindStateRecord> byDimension(String dimension) {
        // 维度标签必须经枚举解析 —— 未知标签要显式失败，
        // 而不是返回空列表冒充「该维度无记录」。
        MindStateDimension resolved = MindStateDimension.fromLabel(dimension);
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "SELECT " + SELECT_COLUMNS
                + " FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ? AND archived = FALSE AND dimension = ?"
                + " ORDER BY created_at DESC";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            statement.setString(3, resolved.label());
            return readRecords(statement);
        } catch (SQLException exception) {
            throw new IllegalStateException("按维度查询心智状态失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 按标识读取心智状态 —— <b>活跃版本优先</b>，活跃不存在时回落到归档版本。
     *
     * <p><b>为什么归档版本也要能被按标识读到</b>：
     * 归档是「覆盖加归档」更新策略的另一半 ——
     * 若旧取值只能靠 {@link #archived(int)} 整批捞出，
     * 那么「这条状态当初是什么」这个问题就<b>答不了</b>，
     * 而它恰恰是纠正与审计要问的问题。
     * 因此按标识查找时，活跃版本优先，活跃不存在则给出归档版本。
     *
     * <p><b>为什么活跃优先</b>：
     * 一个逻辑标识可能同时存在活跃版本与归档版本，
     * 而「此刻生效的判断是哪一条」只能是活跃那条。
     *
     * @param id 状态标识
     * @return 状态；活跃不存在时给出最近的归档版本；两者都没有时返回空
     */
    @Override
    public Optional<MindStateRecord> find(String id) {
        String normalizedId = requireId(id);
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "SELECT " + SELECT_COLUMNS
                + " FROM " + TABLE_NAME
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ?"
                + " ORDER BY archived ASC, created_at DESC";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, normalizedId);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(readRecord(resultSet));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读取心智状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<MindStateRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "SELECT " + SELECT_COLUMNS
                + " FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ? AND archived = TRUE"
                + " ORDER BY created_at DESC"
                + " LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            statement.setInt(3, topK);
            return readRecords(statement);
        } catch (SQLException exception) {
            throw new IllegalStateException("查询已归档心智状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public boolean archive(String id) {
        String normalizedId = requireId(id);
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "UPDATE " + TABLE_NAME
                + " SET archived = TRUE"
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND archived = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, normalizedId);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            return statement.executeUpdate() > 0;
        } catch (SQLException exception) {
            throw new IllegalStateException("归档心智状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public boolean correct(String id, String correctedBy) {
        String normalizedId = requireId(id);
        if (correctedBy == null || correctedBy.isBlank()) {
            throw new IllegalArgumentException("纠正者标识不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "UPDATE " + TABLE_NAME
                + " SET corrected = TRUE"
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND archived = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, normalizedId);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            return statement.executeUpdate() > 0;
        } catch (SQLException exception) {
            throw new IllegalStateException("纠正心智状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public boolean deleteAll() {
        MemoryScope scope = scopeResolver.currentScope();
        String sql = "DELETE FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            return statement.executeUpdate() > 0;
        } catch (SQLException exception) {
            throw new IllegalStateException("删除心智状态失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTED_DIMENSION_COUNT, Integer.toString(MindStateDimension.values().length),
                SUPPORTS_CONFIDENCE_UPDATE, "true",
                SUPPORTS_EVIDENCE_RECOMPUTATION, "false"));
    }

    /**
     * 决定本次写入应当落到哪一条状态上。
     *
     * <p><b>为什么同指纹不同标识要合并成一条</b>：
     * 状态的幂等键是语义指纹（维度 + 归一化取值），不是调用方给的标识 ——
     * 提炼流程会重试，同一句判断被提炼两次若落成两条活跃状态，
     * 「哪条才是当前的」就无从判断。
     *
     * @param scope       当前作用域
     * @param requestedId 调用方给出的状态标识
     * @param fingerprint 本次写入的语义指纹
     * @return 应当写入的状态标识
     */
    private String resolveTargetId(MemoryScope scope, String requestedId, String fingerprint) {
        String normalizedId = requireId(requestedId);
        if (existsInScope(scope, normalizedId)) {
            return normalizedId;
        }
        String fingerprintHit = findIdByFingerprint(scope, fingerprint);
        return fingerprintHit == null ? normalizedId : fingerprintHit;
    }

    /**
     * 判断某条状态是否存在于当前作用域。
     *
     * @param scope 当前作用域
     * @param id    状态标识
     * @return 存在返回 {@code true}
     */
    private boolean existsInScope(MemoryScope scope, String id) {
        String sql = "SELECT id FROM " + TABLE_NAME
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND archived = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询心智状态失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 按语义指纹查出已存在的状态标识。
     *
     * @param scope       当前作用域
     * @param fingerprint 语义指纹
     * @return 命中的状态标识；无命中时返回 {@code null}
     */
    private String findIdByFingerprint(MemoryScope scope, String fingerprint) {
        String sql = "SELECT id FROM " + TABLE_NAME
                + " WHERE tenant_id = ? AND owner_key = ? AND fingerprint = ? AND archived = FALSE"
                + " ORDER BY created_at DESC";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scope.tenantId());
            statement.setString(2, scope.ownerKey());
            statement.setString(3, fingerprint);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString("id") : null;
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("按语义指纹查询心智状态失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把覆写前的旧版本移入归档区。
     *
     * <p><b>为什么要先归档再写入新版本</b>：
     * 直接覆写会把旧取值原地抹掉，
     * 于是「当初为什么这么判断」再也回答不了 ——
     * 而纠正与审计恰恰依赖这条历史。
     * 因此先把旧行标成归档，<b>保留它的内容不动</b>，
     * 再为新版本写入<b>新的一行</b>。
     *
     * <p><b>为什么新版本要另起一行</b>：
     * 同一逻辑标识的归档版本与活跃版本必须<b>同时存在</b>，
     * 否则「旧版本留痕」与「新版本生效」无法兼得 ——
     * 在同一行上覆写会抹掉旧内容，
     * 而表的代理键 {@code row_id} 正是为此存在。
     *
     * <p><b>为什么归档时必须释放活跃键</b>：
     * {@code active_key} 上有唯一约束，而活跃版本只允许一行。
     * 若归档旧版本时留着它的 {@code active_key}，
     * 紧接着写入新版本就会<b>撞上唯一约束</b> ——
     * 而这次撞键恰恰是<b>正常业务路径</b>（覆写一次状态），
     * 不是并发冲突。
     * 因此归档动作必须把 {@code active_key} 置为 {@code NULL}，
     * 把活跃资格<b>交还</b>给新版本。
     *
     * @param scope    当前作用域
     * @param targetId 即将被覆写的状态标识
     */
    private void archivePreviousVersion(MemoryScope scope, String targetId) {
        String sql = "UPDATE " + TABLE_NAME
                + " SET archived = TRUE, " + ACTIVE_KEY_COLUMN + " = NULL"
                + " WHERE id = ? AND tenant_id = ? AND owner_key = ? AND archived = FALSE";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, targetId);
            statement.setString(2, scope.tenantId());
            statement.setString(3, scope.ownerKey());
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("归档心智状态旧版本失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 写入一条活跃状态 —— 每次覆写都新增一行，旧版本作为归档版本留存。
     *
     * <p><b>为什么冲突键是 {@code active_key} 而不是 {@code row_id}</b>：
     * 冲突键必须<b>确定性</b> —— 用随机生成的代理键做冲突键，
     * 它<b>永远不可能冲突</b>，upsert 于是退化成普通插入，
     * 而两个并发写者会同时观察到「没有活跃行」，
     * 各自插入一条活跃行 —— 同一逻辑状态出现<b>两个活跃版本</b>，
     * 于是「此刻生效的判断是哪一条」就无从回答。
     * {@code active_key} 由「作用域 + 逻辑标识」确定，
     * 因此第二个并发写者会命中唯一约束而<b>更新</b>而不是插入副本。
     *
     * <p><b>为什么归档行填 {@code NULL} 而不是别的东西</b>：
     * SQL 标准下唯一约束视多个 {@code NULL} 为互不相等 ——
     * 因此归档历史可以有多行，而活跃版本只有一行。
     * 这一点在 PostgreSQL 与 H2 上行为一致（已实测）。
     *
     * <p><b>为什么 {@code archived} 与 {@code active_key} 必须出现在 upsert 的列清单里</b>：
     * upsert 命中冲突键时<b>只更新列清单里出现的那些列</b>，
     * 未出现的列<b>保持原值</b> ——
     * PostgreSQL 的 {@code ON CONFLICT ... DO UPDATE SET} 与
     * H2 的 {@code MERGE INTO ... KEY (...)} 都是这个语义。
     * 因此 {@code archived} 必须显式参与更新，被重置为 {@code FALSE}。
     *
     * @param stored      待写入的状态
     * @param fingerprint 语义指纹
     */
    private void writeActiveState(MindStateRecord stored, String fingerprint) {
        String sql = dialect.upsertStatement(
                TABLE_NAME,
                "row_id, id, tenant_id, owner_key, dimension, " + VALUE_COLUMN
                        + ", confidence, created_at, corrected, fingerprint, archived, "
                        + ACTIVE_KEY_COLUMN,
                "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?",
                ACTIVE_KEY_COLUMN,
                "id, tenant_id, owner_key, dimension, " + VALUE_COLUMN
                        + ", confidence, created_at, corrected, fingerprint, archived, "
                        + ACTIVE_KEY_COLUMN);
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, newRowId());
            statement.setString(2, stored.id());
            statement.setString(3, stored.tenantId());
            statement.setString(4, stored.ownerKey());
            statement.setString(5, stored.dimension());
            statement.setString(6, stored.value());
            statement.setDouble(7, stored.confidence());
            statement.setTimestamp(8, Timestamp.from(stored.createdAt()));
            statement.setBoolean(9, stored.corrected());
            statement.setString(10, fingerprint);
            // 写活跃版本 —— 归档标记必须被重置，否则新取值会落进一条归档行而不可见。
            statement.setBoolean(11, false);
            statement.setString(12, activeKeyOf(stored.tenantId(), stored.ownerKey(), stored.id()));
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("写入心智状态失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 计算活跃键 —— 作用域与逻辑标识的组合。
     *
     * <p><b>为什么必须带上作用域</b>：
     * 活跃键的唯一约束是<b>全局</b>的（跨租户）。
     * 若只放逻辑标识，两个租户里同名的状态会互相冲突 ——
     * 后写入的那个会命中前一个租户的行并覆盖它，
     * 于是<b>一个租户的状态覆盖了另一个租户的状态</b>。
     *
     * @param tenantId 租户标识
     * @param ownerKey 归属主体标识
     * @param stateId  逻辑状态标识
     * @return 活跃键
     */
    private static String activeKeyOf(String tenantId, String ownerKey, String stateId) {
        return tenantId + ACTIVE_KEY_SEPARATOR + ownerKey + ACTIVE_KEY_SEPARATOR + stateId;
    }

    /**
     * 产生一个物理行标识。
     *
     * <p><b>为什么用时间戳加随机后缀</b>：
     * 代理键必须<b>逐行唯一</b>，而同一毫秒内可能产生多行
     * （覆写一次状态会同时留下归档行与活跃行）。
     * 随机后缀保证同一毫秒内的两次分配不会撞车。
     *
     * @return 新的物理行标识
     */
    private String newRowId() {
        return ROW_ID_PREFIX + clock.millis() + "-" + java.util.UUID.randomUUID();
    }

    /**
     * 读取一批心智状态。
     *
     * @param statement 已绑定参数的查询语句
     * @return 状态列表
     * @throws SQLException 读取失败时抛出
     */
    private List<MindStateRecord> readRecords(PreparedStatement statement) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery()) {
            List<MindStateRecord> records = new ArrayList<>();
            while (resultSet.next()) {
                records.add(readRecord(resultSet));
            }
            return List.copyOf(records);
        }
    }

    /**
     * 从结果集读出一条心智状态。
     *
     * @param resultSet 结果集
     * @return 心智状态
     * @throws SQLException 读取失败时抛出
     */
    private static MindStateRecord readRecord(ResultSet resultSet) throws SQLException {
        Timestamp createdAt = resultSet.getTimestamp("created_at");
        Instant instant = createdAt == null ? Instant.EPOCH : createdAt.toInstant();
        return new MindStateRecord(
                resultSet.getString("id"),
                resultSet.getString("tenant_id"),
                resultSet.getString("owner_key"),
                resultSet.getString("dimension"),
                resultSet.getString(VALUE_COLUMN),
                resultSet.getDouble("confidence"),
                instant,
                resultSet.getBoolean("corrected"));
    }

    /**
     * 校验并规范化状态标识。
     *
     * @param id 状态标识
     * @return 规范化后的标识
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("状态标识不能为空");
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
