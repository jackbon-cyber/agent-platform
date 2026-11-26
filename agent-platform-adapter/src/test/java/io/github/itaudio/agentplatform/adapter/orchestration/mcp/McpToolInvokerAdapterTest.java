package io.github.itaudio.agentplatform.adapter.orchestration.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory;
import io.github.itaudio.agentplatform.spi.orchestration.McpArgumentValidation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 工具调用器的实现专属测试 —— 覆盖契约套件管不到的语义。
 *
 * <p><b>为什么这些断言不在契约套件里</b>：
 * 「参数校验怎么判定缺失」「未连接时调用怎么失败」
 * 是<b>这一种实现</b>的具体语义，
 * 不是所有实现都必须以同样方式做到的 ——
 * 契约只约束「校验结果要能报告缺失」这个<b>可观察</b>行为。
 */
class McpToolInvokerAdapterTest {

    /** 测试使用的工具调用名。 */
    private static final String QUALIFIED_NAME = "contract-server:contract-tool";

    /**
     * 产出一条未连接的调用器。
     *
     * @return 调用器
     */
    private static McpToolInvokerAdapter unconnectedInvoker() {
        return new McpToolInvokerAdapter(new DefaultMcpClientFactory());
    }

    @Test
    @DisplayName("未登记必填参数时校验通过")
    void validationPassesWhenNoRequiredArgumentsAreRegistered() {
        McpArgumentValidation validation =
                unconnectedInvoker().validateArguments(QUALIFIED_NAME, Map.of());

        assertThat(validation.accepted()).isTrue();
        assertThat(validation.missingArguments()).isEmpty();
    }

    @Test
    @DisplayName("登记了必填参数而调用未提供时，校验报告缺失")
    void validationReportsRegisteredButAbsentArguments() {
        McpToolInvokerAdapter invoker = unconnectedInvoker();
        invoker.registerRequiredArguments(QUALIFIED_NAME, List.of("city", "day"));

        McpArgumentValidation validation =
                invoker.validateArguments(QUALIFIED_NAME, Map.of("city", "北京"));

        assertThat(validation.accepted()).isFalse();
        assertThat(validation.missingArguments()).containsExactly("day");
        assertThat(validation.qualifiedName()).isEqualTo(QUALIFIED_NAME);
    }

    @Test
    @DisplayName("必填参数齐备时校验通过")
    void validationPassesWhenAllRequiredArgumentsArePresent() {
        McpToolInvokerAdapter invoker = unconnectedInvoker();
        invoker.registerRequiredArguments(QUALIFIED_NAME, List.of("city", "day"));

        McpArgumentValidation validation = invoker.validateArguments(
                QUALIFIED_NAME, Map.of("city", "北京", "day", "周一"));

        assertThat(validation.accepted()).isTrue();
        assertThat(validation.missingArguments()).isEmpty();
    }

    @Test
    @DisplayName("未连接时调用失败，且错误可定位")
    void invokingWithoutConnectionFailsWithLocatableError() {
        McpToolInvokerAdapter invoker = unconnectedInvoker();

        assertThatThrownBy(() -> invoker.invoke(QUALIFIED_NAME, Map.of()))
                .as("未连接时调用必须失败 —— 谎报成功比失败糟糕得多")
                .isInstanceOf(
                        io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort
                                .McpToolInvokerException.class)
                .hasMessageContaining(QUALIFIED_NAME);
    }

    @Test
    @DisplayName("未连接时工具清单为空")
    void toolDiscoveryIsEmptyWithoutConnection() {
        McpToolInvokerAdapter invoker = unconnectedInvoker();

        assertThat(invoker.discoverTools())
                .as("未连接时确实没有任何可用工具 —— 谎报工具会让模型调用不存在的工具")
                .isEmpty();
        assertThat(invoker.tools())
                .as("已注册工具清单与发现结果在未连接时一致")
                .isEmpty();
    }
}
