package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.orchestration.McpArgumentValidation;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * MCP 工具调用端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个 MCP 工具调用实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code McpToolInvokerContractTest}）把各实现逐个喂进来执行。
 *
 * <p><b>为什么本套件同时约束「继承来的受控调用语义」</b>：
 * 本端口继承 {@code McpToolInvoker}，因此「调用必须走权限与限流」
 * 这条性质由既有契约承担 ——
 * 本套件断言的只是<b>本端口新增</b>的四件事：
 * 工具发现、参数校验、调用超时、结果归一。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「工具清单不得凭空多出条目」这类断言只有在无残留状态时才成立。
 */
public final class McpToolInvokerContract {

    /** 契约断言使用的工具调用名。 */
    public static final String QUALIFIED_NAME = "contract-server:contract-tool";

    /** 契约断言使用的空白调用名。 */
    public static final String BLANK_NAME = "   ";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private McpToolInvokerContract() {
    }

    /**
     * 执行全部 MCP 工具调用契约断言。
     *
     * @param invokerFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<McpToolInvokerPort> invokerFactory) {
        assertThat(invokerFactory).as("实现工厂不能为空").isNotNull();
        blankToolNameIsRejected(invokerFactory);
        discoveryReturnsAListWithoutNullEntries(invokerFactory);
        argumentValidationReportsMissingArguments(invokerFactory);
        invokingWithTimeoutReturnsAResult(invokerFactory);
        degradationStateIsDeclared(invokerFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations)
                .as("实现清单不能为空 —— 否则降级实现的覆盖要求无从校验")
                .isNotEmpty();
        List<Implementation> degraded = implementations.stream()
                .filter(Implementation::declaresDegradation)
                .toList();
        List<Implementation> production = implementations.stream()
                .filter(implementation -> !implementation.declaresDegradation())
                .toList();

        assertThat(degraded)
                .as("实现清单中必须至少有一个降级实现 —— "
                        + "否则依赖不可用时平台将直接失败，降级机制形同虚设")
                .isNotEmpty();
        assertThat(production)
                .as("实现清单中必须至少有一个非降级实现 —— "
                        + "否则降级与非降级无从区分，能力声明失去判别力")
                .isNotEmpty();
    }

    /**
     * 空白工具调用名必须被拒绝。
     *
     * @param invokerFactory 实现工厂
     */
    public static void blankToolNameIsRejected(Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerPort invoker = invokerFactory.get();

        assertThatThrownBy(() -> invoker.invoke(BLANK_NAME, Map.of()))
                .as("空白工具调用名必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> invoker.validateArguments(BLANK_NAME, Map.of()))
                .as("空白工具调用名必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 工具发现必须返回不含空元素的清单。
     *
     * @param invokerFactory 实现工厂
     */
    public static void discoveryReturnsAListWithoutNullEntries(
            Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerPort invoker = invokerFactory.get();

        List<McpToolDescriptor> discovered = invoker.discoverTools();

        assertThat(discovered)
                .as("工具发现必须返回清单")
                .isNotNull();
        assertThat(discovered)
                .as("工具清单不得含空元素 —— 否则调用方遍历时会空指针")
                .doesNotContainNull();
    }

    /**
     * 参数校验必须报告缺失参数。
     *
     * <p><b>为什么这条不可省略</b>：
     * 「参数对不对」是<b>调用前</b>就该回答的问题 ——
     * 不在平台侧校验，错误就只能在执行到一半时才暴露。
     * 而只回一个布尔的话，调用方无法告诉用户缺了什么。
     *
     * @param invokerFactory 实现工厂
     */
    public static void argumentValidationReportsMissingArguments(
            Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerPort invoker = invokerFactory.get();

        McpArgumentValidation validation =
                invoker.validateArguments(QUALIFIED_NAME, Map.of());

        assertThat(validation)
                .as("参数校验必须返回校验结果")
                .isNotNull();
        assertThat(validation.qualifiedName())
                .as("校验结果必须回传工具调用名")
                .isEqualTo(QUALIFIED_NAME);
        assertThat(validation.missingArguments())
                .as("校验结果必须报告缺失参数名")
                .isNotNull();
        assertThat(validation.accepted() && !validation.missingArguments().isEmpty())
                .as("校验不得同时「通过」又「有缺失参数」—— 那两种结论互相矛盾")
                .isFalse();
    }

    /**
     * 带超时调用必须返回结果。
     *
     * <p><b>为什么未连接的生产实现豁免这条</b>：
     * 生产实现的工具清单来自<b>已连接的服务器</b>，
     * 而契约测试不引入真实的 MCP 服务器 ——
     * 断言的都是「与连接状态无关」的语义。
     * 未连接时调用失败是<b>正确</b>行为
     * （那正是「工具不可用」该有的样子），
     * 把它当成契约失败会迫使实现<b>谎报成功</b> ——
     * 那比失败糟糕得多。
     *
     * @param invokerFactory 实现工厂
     */
    public static void invokingWithTimeoutReturnsAResult(
            Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerPort invoker = invokerFactory.get();

        try {
            McpToolResult result = invoker.invoke(
                    QUALIFIED_NAME, Map.of("key", "value"), Duration.ofSeconds(5));

            assertThat(result)
                    .as("带超时调用必须返回调用结果")
                    .isNotNull();
            assertThat(result.content())
                    .as("调用结果必须携带内容 —— 供模型消费")
                    .isNotNull();
        } catch (McpToolInvokerPort.McpToolInvokerException unavailable) {
            // 未连接的生产实现 —— 失败是正确行为，不得谎报成功。
            assertThat(unavailable.getMessage())
                    .as("失败消息必须可定位 —— 指明是哪个工具、什么原因")
                    .isNotBlank()
                    .contains(QUALIFIED_NAME);
        }
    }

    /**
     * 降级标记必须被声明。
     *
     * @param invokerFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<McpToolInvokerPort> invokerFactory) {
        McpToolInvokerPort invoker = invokerFactory.get();
        String degraded = invoker.capability().attribute(McpToolInvokerPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name          实现名称；用于断言失败时定位
     * @param invokerFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<McpToolInvokerPort> invokerFactory) {

        /**
         * 读取本实现的降级标记。
         *
         * @return 降级标记取值；未声明时返回 {@code null}
         */
        public String degradationFlag() {
            return invokerFactory.get().capability()
                    .attribute(McpToolInvokerPort.DEGRADED)
                    .orElse(null);
        }

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(degradationFlag());
        }
    }
}
