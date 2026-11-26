package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.permission.PermissionEngine;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 工具接入框架工具容器的行为守护。
 *
 * <p><b>为什么必须测在 adapter 包内</b>：框架的 {@code Toolkit} 是框架类型，
 * 不得出现在 adapter 的公开 API 上 ——
 * {@code HarnessAgentBuilder#toolkit()} 是<b>包级可见</b>的，
 * 只能在同包测试中读取它。框架侧行为的验证同理：
 * 只有 adapter 层允许出现框架类型。
 *
 * <p><b>验证的不是「调用了某个方法」</b>：本测试直接驱动框架的
 * {@code Toolkit} 与 {@code PermissionEngine}，
 * 验证 MCP 工具确实<b>进了框架工具容器</b>、<b>能被框架调用</b>、
 * 且在默认拒绝时拿到<b>显式 deny 规则</b>（审计原因记为「平台策略拒绝」
 * 而非「用户不可用」）。
 */
class HarnessAgentBuilderMcpToolsTest {

    @Test
    @DisplayName("mcpTools 注册的工具真的进了框架 Toolkit，且注册名就是调用名")
    void mcpToolsAreRegisteredIntoTheFrameworkToolkit() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        // 关键断言：工具在框架工具容器里 —— 不是「记了个列表」。
        AgentTool registered = builder.toolkit().getTool("ns_search");
        assertThat(registered)
                .as("MCP 工具必须真的注册进框架 Toolkit")
                .isNotNull();
        assertThat(registered.getName()).isEqualTo("ns_search");
        assertThat(registered.getDescription()).isEqualTo("搜索工具");
        assertThat(invoker.invocations).isEmpty();
    }

    @Test
    @DisplayName("框架调用 MCP 工具时真的落到平台调用器（调用链接通）")
    void frameworkInvocationReachesThePlatformInvoker() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        AgentTool registered = builder.toolkit().getTool("ns_search");
        assertThat(registered).isNotNull();

        registered.callAsync(ToolCallParam.builder().input(Map.of("q", "x")).build()).block();

        assertThat(invoker.invocations)
                .as("框架调用必须落到平台调用器")
                .containsExactly("ns_search");
    }

    @Test
    @DisplayName("框架调用 MCP 工具时参数被完整传递")
    void frameworkInvocationPassesArgumentsThrough() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        builder.toolkit().getTool("ns_search").callAsync(
                ToolCallParam.builder().input(Map.of("q", "值")).build()).block();

        assertThat(invoker.lastArguments).containsEntry("q", "值");
    }

    @Test
    @DisplayName("MCP 工具名重名时拒绝注册并指明冲突的工具名")
    void duplicateToolNamesAreRejected() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        assertThatThrownBy(() -> builder.mcpTools(
                List.of(descriptor("other", "search", "ns_search")), invoker))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ns_search");
    }

    @Test
    @DisplayName("默认拒绝时 MCP 工具名回填进框架权限上下文，拿到显式 deny 规则")
    void mcpToolNamesAreBackfilledIntoTheFrameworkPermissionContext() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        // 先设权限策略（默认拒绝），再注册 MCP 工具 ——
        // 注册发生在权限上下文建立之后，因此必须重建上下文才能带上 MCP 工具名。
        builder.permissionPolicy(PermissionPolicy.DENY, Map.of(), List.of());
        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        PermissionContextState context = builder.permissionContext();
        assertThat(context).isNotNull();
        assertThat(context.getDenyRules())
                .as("MCP 工具名必须回填进框架权限上下文的已知工具清单")
                .containsKey("ns_search");
        assertThat(context.getDenyRules().get("ns_search"))
                .as("显式拒绝规则的来源标记为平台策略")
                .anySatisfy(rule -> assertThat(rule.source()).isEqualTo("agent-platform"));

        PermissionDecision decision = new PermissionEngine(context)
                .checkPermission(toolNamed("ns_search"), Map.of())
                .block();
        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    @DisplayName("未声明 permission 能力时框架权限上下文不被 MCP 注册改写")
    void mcpToolRegistrationWithoutPermissionPolicyIsHarmless() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        // 没有权限策略时不应凭空造一个上下文。
        assertThat(builder.permissionContext()).isNull();
    }

    @Test
    @DisplayName("显式允许的 MCP 工具不被默认拒绝规则覆盖")
    void explicitlyAllowedMcpToolIsNotDeniedByDefault() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        RecordingInvoker invoker = new RecordingInvoker();

        builder.permissionPolicy(
                PermissionPolicy.DENY, Map.of("ns_search", PermissionPolicy.ALLOW), List.of());
        builder.mcpTools(List.of(descriptor("acme", "search", "ns_search")), invoker);

        PermissionContextState context = builder.permissionContext();
        assertThat(context).isNotNull();

        PermissionDecision decision = new PermissionEngine(context)
                .checkPermission(toolNamed("ns_search"), Map.of())
                .block();
        assertThat(decision.getBehavior())
                .as("逐工具策略优先于默认策略")
                .isEqualTo(PermissionBehavior.ALLOW);
    }

    // ---- 夹具 -----------------------------------------------------------------------

    /**
     * 构造一个 MCP 工具描述。
     *
     * @param serverName    服务器名称
     * @param toolName      原始工具名
     * @param qualifiedName 调用名
     * @return 工具描述
     */
    private static McpToolDescriptor descriptor(
            String serverName, String toolName, String qualifiedName) {
        return new McpToolDescriptor(
                serverName + "/" + toolName, toolName, "搜索工具", qualifiedName, serverName);
    }

    /**
     * 构造一个同名框架工具。
     *
     * @param name 工具名
     * @return 框架工具
     */
    private static ToolBase toolNamed(String name) {
        return new TestTool(
                ToolBase.builder()
                        .name(name)
                        .description("测试工具")
                        .inputSchema(Map.of()));
    }

    /**
     * 记录调用的平台调用器替身。
     */
    private static final class RecordingInvoker implements McpToolInvoker {

        /** 实际发生的调用名。 */
        private final List<String> invocations = new ArrayList<>();

        /** 最近一次调用的参数。 */
        private Map<String, Object> lastArguments = Map.of();

        @Override
        public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
            invocations.add(qualifiedName);
            lastArguments = arguments == null ? Map.of() : arguments;
            return McpToolResult.success("结果", "acme");
        }

        @Override
        public List<McpToolDescriptor> tools() {
            return List.of();
        }
    }

    /** 测试用的具体工具 —— {@code ToolBase.Builder} 面向子类，故需一个最小实现。 */
    private static final class TestTool extends ToolBase {

        /**
         * 构造测试工具。
         *
         * @param builder 已配置好的构建器
         */
        private TestTool(Builder builder) {
            super(builder);
        }
    }
}
