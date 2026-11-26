package io.github.itaudio.agentplatform.adapter.orchestration.subagent;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.SubAgentExecutorContract;
import io.github.itaudio.agentplatform.adapter.orchestration.subagent.FallbackSubAgentExecutor;
import io.github.itaudio.agentplatform.adapter.orchestration.subagent.InProcessSubAgentExecutor;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 子智能体执行端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link SubAgentExecutorContract} 的全部断言约束。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SubAgentExecutorContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么要登记</b>：门禁按「已验证实现清单」核对本次装配选中的实现。
     * 不登记的实现会被门禁拒绝进入装配 —— 这正是「新增实现却忘了加进契约测试」
     * 应当被拦住的情形。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InProcessSubAgentExecutor.IMPLEMENTATION_ID,
                FallbackSubAgentExecutor.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("orchestration.subagent", implementationId);
        }
    }

    /**
     * 全部子智能体执行实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "InProcessSubAgentExecutor（生产实现）",
                        (Supplier<SubAgentExecutorPort>) () -> new InProcessSubAgentExecutor(
                                request -> "生产实现输出")),
                Arguments.of(
                        "FallbackSubAgentExecutor（降级实现）",
                        (Supplier<SubAgentExecutorPort>) FallbackSubAgentExecutor::new));
    }

    @ParameterizedTest(name = "子智能体执行契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部子智能体执行实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorContract.verify(executorFactory);
    }

    @Test
    @DisplayName("契约 实现清单中必须同时存在降级实现与非降级实现")
    void implementationListCoversBothDegradedAndProduction() {
        List<SubAgentExecutorContract.Implementation> implementations = List.of(
                new SubAgentExecutorContract.Implementation(
                        "InProcessSubAgentExecutor（生产实现）",
                        () -> new InProcessSubAgentExecutor(request -> "生产实现输出")),
                new SubAgentExecutorContract.Implementation(
                        "FallbackSubAgentExecutor（降级实现）",
                        FallbackSubAgentExecutor::new));

        SubAgentExecutorContract.implementationsMustIncludeBothDegradedAndProduction(implementations);
    }
}
