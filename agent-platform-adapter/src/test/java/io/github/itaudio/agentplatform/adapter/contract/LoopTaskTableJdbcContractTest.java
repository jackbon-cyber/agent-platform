package io.github.itaudio.agentplatform.adapter.contract;

import io.github.itaudio.agentplatform.adapter.loop.jdbc.JdbcLoopTaskTableAdapter;
import io.github.itaudio.agentplatform.adapter.loop.jdbc.LoopTaskTableSqlDialect;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 闭环任务表 JDBC 实现的契约测试 —— 用 H2 跑，无需 Docker。
 *
 * <p><b>为什么用 H2 的 PostgreSQL 兼容模式而不是 Testcontainers</b>：
 * Testcontainers 需要拉镜像，在本机拉不到时会整类跳过 ——
 * 于是「契约是否被满足」这件事<b>没有答案</b>，而不是「答案是通过」。
 * H2 的 PostgreSQL 模式能跑同一条契约断言，让它有确定答案。
 *
 * <p><b>但 H2 替代不了 PostgreSQL 的集成验证</b>：
 * {@code JdbcLoopTaskTableAdapterIntegrationTest} 用真实 PostgreSQL 验证
 * 迁移脚本、{@code ON CONFLICT} 语法与租户隔离 ——
 * 那些是 H2 兼容模式覆盖不到的。
 * 两层各有职责，缺一不可。
 *
 * <p><b>为什么 JDBC 实现的契约测试放在 adapter 的 contract 包</b>：
 * 契约断言必须与其它实现<b>逐字相同</b> ——
 * 复制一份到 jdbc 包里就变成了两套断言，比没有共享套件更糟。
 */
class LoopTaskTableJdbcContractTest {

    /**
     * 数据库连接 URL。
     */
    private String jdbcUrl;

    /**
     * 准备一个干净的内存数据库 —— 表结构与迁移脚本一致。
     *
     * @throws SQLException 数据库准备失败时抛出
     */
    @BeforeEach
    void prepareDatabase() throws SQLException {
        jdbcUrl = "jdbc:h2:mem:loopcontract_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS agent_platform_loop_task ("
                    + "task_id VARCHAR(128) NOT NULL PRIMARY KEY, "
                    + "tenant_id VARCHAR(128) NOT NULL DEFAULT 'default', "
                    + "title VARCHAR(512) NOT NULL, "
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP)");
            statement.execute("CREATE TABLE IF NOT EXISTS agent_platform_loop_state_record ("
                    + "record_id VARCHAR(128) NOT NULL PRIMARY KEY, "
                    + "task_id VARCHAR(128) NOT NULL, "
                    + "tenant_id VARCHAR(128) NOT NULL DEFAULT 'default', "
                    + "state VARCHAR(32) NOT NULL, "
                    + "role VARCHAR(32) NOT NULL, "
                    + "evidence CLOB NOT NULL, "
                    + "collected_by VARCHAR(128) NOT NULL, "
                    + "collected_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "version_binding CLOB NOT NULL, "
                    + "occurred_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "CONSTRAINT fk_loop_record_task FOREIGN KEY (task_id) "
                    + "REFERENCES agent_platform_loop_task (task_id))");
            statement.execute("CREATE TABLE IF NOT EXISTS agent_platform_loop_version_binding ("
                    + "task_id VARCHAR(128) NOT NULL PRIMARY KEY, "
                    + "tenant_id VARCHAR(128) NOT NULL DEFAULT 'default', "
                    + "code_commit VARCHAR(128), "
                    + "target_build VARCHAR(128), "
                    + "deployed_build VARCHAR(128), "
                    + "verify_env VARCHAR(128), "
                    + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        }
    }

    /**
     * 取得被测端口实现。
     *
     * @return 端口实现
     */
    private LoopTaskTablePort port() {
        // H2 内存库的默认用户就是 SA —— 用默认连接而非显式用户名口令，
        // 免去「建用户」这一步（内存库每次都是新的）。
        //
        // 方言用 H2 的：PostgreSQL 的 ON CONFLICT 在 H2 上不被支持，
        // 而契约要验的是「持久化语义」而不是「某段专有语法」。
        return new JdbcLoopTaskTableAdapter(
                () -> DriverManager.getConnection(jdbcUrl),
                "default",
                LoopTaskTableSqlDialect.H2.INSTANCE);
    }

    @Test
    @DisplayName("契约 追加后轨迹长度正确且顺序正确")
    void 追加后轨迹长度正确且顺序正确() {
        LoopTaskTableContract.shouldAppendAndReturnTrajectory(port());
    }

    @Test
    @DisplayName("契约 首次失败记录永不被覆盖")
    void 首次失败记录永不被覆盖() {
        LoopTaskTableContract.shouldNeverOverwriteFirstFailure(port());
    }

    @Test
    @DisplayName("契约 当前状态取最新一条记录")
    void 当前状态取最新一条记录() {
        LoopTaskTableContract.shouldReturnLatestAsCurrentState(port());
    }

    @Test
    @DisplayName("契约 无记录时返回空而非报错")
    void 无记录时返回空而非报错() {
        LoopTaskTableContract.shouldReturnEmptyForUnknownTask(port());
    }

    @Test
    @DisplayName("契约 按当前状态查询待办")
    void 按当前状态查询待办() {
        LoopTaskTableContract.shouldFindByCurrentState(port());
    }

    @Test
    @DisplayName("契约 版本绑定可写入并读回")
    void 版本绑定可写入并读回() {
        LoopTaskTableContract.shouldPersistVersionBinding(port());
    }

    @Test
    @DisplayName("契约 空白标识被拒绝")
    void 空白标识被拒绝() {
        LoopTaskTableContract.shouldRejectBlankTaskId(port());
    }

    @Test
    @DisplayName("契约 空证据被拒绝")
    void 空证据被拒绝() {
        LoopTaskTableContract.shouldRejectNullEvidence(port());
    }

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>登记是给生产门禁看的凭据</b>：它说的是「这个实现通过了契约」。
     */
    @org.junit.jupiter.api.AfterAll
    static void registerVerifiedImplementations() {
        ContractVerificationRegistry.markVerified(
                LoopTaskTablePort.PORT_ID, JdbcLoopTaskTableAdapter.IMPLEMENTATION_ID);
    }
}
