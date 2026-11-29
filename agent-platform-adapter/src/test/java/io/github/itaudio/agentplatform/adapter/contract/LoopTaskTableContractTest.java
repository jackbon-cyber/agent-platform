package io.github.itaudio.agentplatform.adapter.contract;

import io.github.itaudio.agentplatform.adapter.loop.memory.InMemoryLoopTaskTableAdapter;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 闭环任务表端口契约测试 —— 把同一组断言喂给内存态与 JDBC 两个实现。
 *
 * <p><b>为什么内存态实现也要过同一套断言</b>：
 * 降级的是持久性，不是数据模型。
 * 若降级实现允许覆盖状态记录，那么「首次失败记录永不被覆盖」这条性质
 * 就只在生产环境成立 —— 而开发环境恰恰最需要它被守护。
 */
class LoopTaskTableContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>登记是给生产门禁看的凭据</b>：它说的是「这个实现通过了契约」。
     */
    @org.junit.jupiter.api.AfterAll
    static void registerVerifiedImplementations() {
        ContractVerificationRegistry.markVerified(
                LoopTaskTablePort.PORT_ID, InMemoryLoopTaskTableAdapter.IMPLEMENTATION_ID);
    }

    /**
     * 提供待测实现 —— 内存态一个。
     *
     * <p>JDBC 实现的同一组断言在
     * {@code JdbcLoopTaskTableAdapterIntegrationTest} 中执行
     * —— 那一组需要真实数据库，属集成测试，不放在这里。
     *
     * @return 实现与名称的组合
     */
    static Stream<Arguments> implementations() {
        return Stream.of(Arguments.of("in-memory"));
    }

    /**
     * 断言追加后轨迹长度正确且顺序正确。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("追加后轨迹长度正确且顺序正确")
    void 追加后轨迹长度正确且顺序正确(String name) {
        LoopTaskTableContract.shouldAppendAndReturnTrajectory(port(name));
    }

    /**
     * 断言首次失败记录永不被覆盖。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("首次失败记录永不被覆盖")
    void 首次失败记录永不被覆盖(String name) {
        LoopTaskTableContract.shouldNeverOverwriteFirstFailure(port(name));
    }

    /**
     * 断言当前状态取最新一条记录。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("当前状态取最新一条记录")
    void 当前状态取最新一条记录(String name) {
        LoopTaskTableContract.shouldReturnLatestAsCurrentState(port(name));
    }

    /**
     * 断言无记录时返回空而非报错。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("无记录时返回空而非报错")
    void 无记录时返回空而非报错(String name) {
        LoopTaskTableContract.shouldReturnEmptyForUnknownTask(port(name));
    }

    /**
     * 断言按当前状态查询待办。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("按当前状态查询待办")
    void 按当前状态查询待办(String name) {
        LoopTaskTableContract.shouldFindByCurrentState(port(name));
    }

    /**
     * 断言版本绑定可写入并读回。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("版本绑定可写入并读回")
    void 版本绑定可写入并读回(String name) {
        LoopTaskTableContract.shouldPersistVersionBinding(port(name));
    }

    /**
     * 断言空白标识被拒绝。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("空白标识被拒绝")
    void 空白标识被拒绝(String name) {
        LoopTaskTableContract.shouldRejectBlankTaskId(port(name));
    }

    /**
     * 断言空证据被拒绝。
     *
     * @param name 实现名称
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("implementations")
    @DisplayName("空证据被拒绝")
    void 空证据被拒绝(String name) {
        LoopTaskTableContract.shouldRejectNullEvidence(port(name));
    }

    /**
     * 构造被测端口实现。
     *
     * @param name 实现名称
     * @return 端口实现
     */
    private LoopTaskTablePort port(String name) {
        return switch (name) {
            case "in-memory" -> new InMemoryLoopTaskTableAdapter();
            default -> throw new IllegalArgumentException("未知实现: " + name);
        };
    }
}
