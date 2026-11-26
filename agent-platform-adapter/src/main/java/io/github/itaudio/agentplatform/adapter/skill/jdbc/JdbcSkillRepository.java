package io.github.itaudio.agentplatform.adapter.skill.jdbc;

import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 关系型数据库仓库技能来源 —— 以纯 JDBC 实现。
 *
 * <p><b>内置来源之二</b>（5.13）：与 {@code GitSkillRepository} 并列
 * 构成「版本控制仓库 + 关系型数据库仓库」两种来源。
 * 两者实现同一份 {@link SkillRepository} 契约，
 * 切换来源时<b>同一份智能体定义无需修改</b>。
 *
 * <p><b>只依赖 JDK 的 {@code java.sql.*}</b>：不引入任何数据库驱动 ——
 * 驱动由部署侧在运行时提供（本类只经 {@link ConnectionProvider} 取得连接）。
 * 内网 Maven 拉不到也不需要具体驱动，
 * 且 adapter 的公开 API 上不出现任何第三方类型。
 *
 * <p><b>契约参数必须真生效</b>：{@code maxRows} 限制返回条数，
 * 它由 JDBC 的 {@code setMaxRows} 真实落到执行计划上 ——
 * 不是查完再截断。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class JdbcSkillRepository implements SkillRepository {

    /** 来源标识 —— 与 {@code skills.source} 的枚举取值逐字一致。 */
    public static final String SOURCE_ID = "DB";

    /** 默认查询语句 —— 从技能表读取名称与描述。 */
    public static final String DEFAULT_QUERY =
            "SELECT skill_id, skill_name, skill_description, skill_content FROM agent_skill";

    /** 连接提供者 —— 取得 JDBC 连接。 */
    private final ConnectionProvider connectionProvider;

    /** 查询语句。 */
    private final String query;

    /** 返回条数上限；用于 {@code setMaxRows}。 */
    private final int maxRows;

    /**
     * 创建关系型数据库仓库技能来源。
     *
     * @param connectionProvider 连接提供者；不可为 {@code null}
     * @param maxRows            返回条数上限；必须为正整数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public JdbcSkillRepository(ConnectionProvider connectionProvider, int maxRows) {
        this(connectionProvider, DEFAULT_QUERY, maxRows);
    }

    /**
     * 创建关系型数据库仓库技能来源。
     *
     * @param connectionProvider 连接提供者；不可为 {@code null}
     * @param query              查询语句；不可为空白
     * @param maxRows            返回条数上限；必须为正整数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public JdbcSkillRepository(
            ConnectionProvider connectionProvider, String query, int maxRows) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接提供者不能为空");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("查询语句不能为空");
        }
        if (maxRows <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + maxRows);
        }
        this.connectionProvider = connectionProvider;
        this.query = query.trim();
        this.maxRows = maxRows;
    }

    @Override
    public String id() {
        return SOURCE_ID;
    }

    @Override
    public List<SkillDescriptor> load() {
        List<SkillDescriptor> descriptors = new ArrayList<>();
        try (Connection connection = connectionProvider.connection()) {
            if (connection == null) {
                throw new SkillRepositoryException(
                        "技能来源 " + SOURCE_ID + " 的连接提供者返回了 null 连接");
            }
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                // 条数上限真实落到执行计划上 —— 不是查完再截断。
                statement.setMaxRows(maxRows);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        String skillId = resultSet.getString("skill_id");
                        String name = resultSet.getString("skill_name");
                        String description = resultSet.getString("skill_description");
                        String content = resultSet.getString("skill_content");
                        if (skillId == null || skillId.isBlank()) {
                            throw new SkillRepositoryException(
                                    "技能来源 " + SOURCE_ID + " 的技能记录缺少 skill_id");
                        }
                        if (name == null || name.isBlank()) {
                            throw new SkillRepositoryException(
                                    "技能来源 " + SOURCE_ID + " 的技能记录缺少 skill_name: " + skillId);
                        }
                        if (description == null || description.isBlank()) {
                            throw new SkillRepositoryException(
                                    "技能来源 " + SOURCE_ID + " 的技能记录缺少 skill_description: " + skillId);
                        }
                        descriptors.add(new SkillDescriptor(
                                skillId.trim(),
                                name.trim(),
                                description.trim(),
                                content == null ? "" : content,
                                SOURCE_ID));
                    }
                }
            }
        } catch (SQLException exception) {
            // 数据库不可达 —— 失败须可定位，由能力侧按配置处置。
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 加载技能失败: " + exception.getMessage(), exception);
        }
        return List.copyOf(descriptors);
    }

    /**
     * JDBC 连接提供者 —— 让部署侧注入连接（及驱动）。
     *
     * <p><b>为什么是接口</b>：本类不自己打开连接 ——
     * 连接池、事务边界与凭据管理都是部署侧的事。
     * 接口只承诺「给出一个连接」，不承诺任何驱动的类型。
     */
    @FunctionalInterface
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
