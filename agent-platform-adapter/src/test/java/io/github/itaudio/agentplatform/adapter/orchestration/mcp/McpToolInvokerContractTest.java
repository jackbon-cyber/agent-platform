package io.github.itaudio.agentplatform.adapter.orchestration.mcp;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.McpToolInvokerContract;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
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
 * MCP 工具调用端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link McpToolInvokerContract} 的全部断言约束。
 *
 * <p><b>生产实现为什么用「未连接」状态参与契约测试</b>：
 * 生产实现的工具清单来自<b>已连接的服务器</b>，
 * 而契约测试不引入真实的 MCP 服务器 ——
 * 断言的都是「与连接状态无关」的语义
 * （空白名拒绝、参数校验报告缺失、超时调用返回结果）。
 * 依赖连接状态的语义由生产实现自身的测试覆盖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpToolInvokerContractTest {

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
                McpToolInvokerAdapter.IMPLEMENTATION_ID,
                FallbackMcpToolInvoker.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("orchestration.mcp", implementationId);
        }
    }

    /**
     * 全部 MCP 工具调用实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "McpToolInvokerAdapter（生产实现）",
                        (Supplier<McpToolInvokerPort>) () -> new McpToolInvokerAdapter(
                                new io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory())),
                Arguments.of(
                        "FallbackMcpToolInvoker（降级实现）",
                        (Supplier<McpToolInvokerPort>) FallbackMcpToolInvoker::new));
    }

    @ParameterizedTest(name = "MCP 工具调用契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部 MCP 工具调用实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerContract.verify(invokerFactory);
    }

    @Test
    @DisplayName("契约 实现清单中必须同时存在降级实现与非降级实现")
    void implementationListCoversBothDegradedAndProduction() {
        List<McpToolInvokerContract.Implementation> implementations = List.of(
                new McpToolInvokerContract.Implementation(
                        "McpToolInvokerAdapter（生产实现）",
                        () -> new McpToolInvokerAdapter(
                                new io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory())),
                new McpToolInvokerContract.Implementation(
                        "FallbackMcpToolInvoker（降级实现）",
                        FallbackMcpToolInvoker::new));

        McpToolInvokerContract.implementationsMustIncludeBothDegradedAndProduction(implementations);
    }
}
