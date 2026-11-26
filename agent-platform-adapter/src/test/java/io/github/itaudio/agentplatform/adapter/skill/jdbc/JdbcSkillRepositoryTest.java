package io.github.itaudio.agentplatform.adapter.skill.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 关系型数据库仓库技能来源的行为守护（5.13）。
 *
 * <p><b>不引入数据库驱动</b>：本测试以 JDBC 接口的<b>动态代理替身</b>驱动 ——
 * 既验证「只依赖 {@code java.sql.*}」这条约束，
 * 也让「条数上限真实落到 {@code setMaxRows}」成为可断言的事实
 * （而不是查完再截断）。
 *
 * <p><b>为什么用动态代理而非手写实现类</b>：
 * {@code ResultSet} / {@code PreparedStatement} 的接口面极宽，
 * 手写实现会淹没测试意图，且每遇 JDK 升版就多一批编译错误。
 * 代理只实现本测试真正关心的几个方法。
 */
class JdbcSkillRepositoryTest {

    @Test
    @DisplayName("5.13 数据库中的技能以带名称与描述的资源形式加载")
    void skillsAreLoadedWithNameAndDescription() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {"s-1", "数据分析", "对结构化数据做汇总", "正文一"});
        rows.add(new Object[] {"s-2", "报告生成", "把分析结果排版为报告", "正文二"});
        AtomicInteger maxRows = new AtomicInteger();

        SkillRepository repository = new JdbcSkillRepository(
                () -> connection(rows, maxRows), 10);
        List<SkillDescriptor> skills = repository.load();

        assertThat(skills).hasSize(2);
        assertThat(skills)
                .as("每个技能具备名称与描述")
                .allSatisfy(descriptor -> {
                    assertThat(descriptor.name()).isNotBlank();
                    assertThat(descriptor.description()).isNotBlank();
                });
        assertThat(skills)
                .extracting(SkillDescriptor::id)
                .containsExactly("s-1", "s-2");
        assertThat(skills)
                .as("技能保留来源标识")
                .extracting(SkillDescriptor::source)
                .containsOnly(JdbcSkillRepository.SOURCE_ID);
    }

    @Test
    @DisplayName("5.13 条数上限真实落到 setMaxRows —— 不是查完再截断")
    void maxRowsIsEnforcedByTheStatement() {
        List<Object[]> rows = new ArrayList<>();
        for (int index = 1; index <= 10; index++) {
            rows.add(new Object[] {"s-" + index, "技能" + index, "描述" + index, "正文"});
        }
        AtomicInteger maxRows = new AtomicInteger();

        SkillRepository repository = new JdbcSkillRepository(
                () -> connection(rows, maxRows), 3);

        assertThat(repository.load())
                .as("返回条数受上限约束")
                .hasSize(3);
        assertThat(maxRows.get())
                .as("上限真实落到 JDBC 语句上")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("5.13 数据库不可达时加载失败并给出可定位原因，不静默忽略")
    void unreachableDatabaseFailsLoudly() {
        SkillRepository repository = new JdbcSkillRepository(() -> {
            throw new SQLException("连接被拒绝");
        }, 10);

        assertThatThrownBy(repository::load)
                .as("数据库不可达 → 加载失败并指明原因")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("连接被拒绝");
    }

    @Test
    @DisplayName("5.13 缺少描述的技能记录加载失败并给出可定位原因，不静默跳过")
    void recordWithoutDescriptionFailsLoudly() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {"s-1", "数据分析", null, "正文"});
        AtomicInteger maxRows = new AtomicInteger();

        SkillRepository repository = new JdbcSkillRepository(
                () -> connection(rows, maxRows), 10);

        assertThatThrownBy(repository::load)
                .as("缺少描述 → 加载失败并指明是哪个技能")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("skill_description")
                .hasMessageContaining("s-1");
    }

    @Test
    @DisplayName("5.13 缺少标识的技能记录加载失败并给出可定位原因，不静默跳过")
    void recordWithoutIdFailsLoudly() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {null, "数据分析", "描述", "正文"});
        AtomicInteger maxRows = new AtomicInteger();

        SkillRepository repository = new JdbcSkillRepository(
                () -> connection(rows, maxRows), 10);

        assertThatThrownBy(repository::load)
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("skill_id");
    }

    /**
     * 构造一个 JDBC 连接替身 —— 只支持 {@code prepareStatement}。
     *
     * @param rows    结果行（skill_id / skill_name / skill_description / skill_content）
     * @param maxRows 记录 {@code setMaxRows} 实参的槽位
     * @return 连接替身
     */
    private static Connection connection(List<Object[]> rows, AtomicInteger maxRows) {
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                JdbcSkillRepositoryTest.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("setMaxRows".equals(name)) {
                        maxRows.set((Integer) args[0]);
                        return null;
                    }
                    if ("executeQuery".equals(name)) {
                        return resultSet(rows, maxRows.get());
                    }
                    if ("close".equals(name)) {
                        return null;
                    }
                    if ("toString".equals(name)) {
                        return "StubPreparedStatement";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    throw new SQLException("不支持的操作: " + name);
                });

        return (Connection) Proxy.newProxyInstance(
                JdbcSkillRepositoryTest.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("prepareStatement".equals(name)) {
                        return statement;
                    }
                    if ("close".equals(name)) {
                        return null;
                    }
                    if ("isClosed".equals(name)) {
                        return Boolean.FALSE;
                    }
                    if ("toString".equals(name)) {
                        return "StubConnection";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    throw new SQLException("不支持的操作: " + name);
                });
    }

    /**
     * 构造一个结果集替身。
     *
     * @param rows    全部结果行
     * @param maxRows 返回条数上限
     * @return 结果集替身
     */
    private static ResultSet resultSet(List<Object[]> rows, int maxRows) {
        List<Object[]> limited = rows.subList(0, Math.min(maxRows, rows.size()));
        int[] cursor = {-1};

        return (ResultSet) Proxy.newProxyInstance(
                JdbcSkillRepositoryTest.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("next".equals(name)) {
                        cursor[0]++;
                        return cursor[0] < limited.size();
                    }
                    if ("getString".equals(name)) {
                        int index = columnIndex((String) args[0]);
                        if (index < 0) {
                            return null;
                        }
                        return limited.get(cursor[0])[index];
                    }
                    if ("close".equals(name)) {
                        return null;
                    }
                    if ("wasNull".equals(name)) {
                        return Boolean.FALSE;
                    }
                    if ("toString".equals(name)) {
                        return "StubResultSet";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    throw new SQLException("不支持的操作: " + name);
                });
    }

    /**
     * 返回列名在结果行中的下标。
     *
     * @param columnLabel 列名
     * @return 下标；未知列返回 -1
     */
    private static int columnIndex(String columnLabel) {
        if ("skill_id".equals(columnLabel)) {
            return 0;
        }
        if ("skill_name".equals(columnLabel)) {
            return 1;
        }
        if ("skill_description".equals(columnLabel)) {
            return 2;
        }
        if ("skill_content".equals(columnLabel)) {
            return 3;
        }
        return -1;
    }
}
