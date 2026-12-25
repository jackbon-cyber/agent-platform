package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.config.McpRegistryPort;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort.McpServerRegistration;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort.RegisteredMcpServer;
import io.github.itaudio.agentplatform.spi.mcp.McpServerToolDefinition;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * MCP 注册中心端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：把「一个 MCP 注册中心实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器逐个喂给全部实现执行。
 *
 * <p><b>为什么「重复注册幂等更新」是契约要求</b>：
 * MCP 服务重启后会以相同 (serverName, version) 重新注册，
 * 若实现报错或产生重复条目，工具目录就会出现同一服务器的两个版本共存。
 *
 * <p><b>为什么「注销幂等」是契约要求</b>：
 * 注销常出现在清理路径上，目标可能已被删除，此时必须成功返回。
 *
 * <p><b>为什么「Schema 在契约层校验」是契约要求</b>：
 * 参数定义非法意味着 Agent 会拿错误 Schema 组织调用，
 * 错误会等到执行期才暴露；契约层拒绝可使失败前移，
 * 且平台与注册中心对「合法」只有一个口径。
 */
public final class McpRegistryContract {

    /** 契约断言使用的服务器名。 */
    public static final String SERVER_NAME = "contract-mcp-server";

    /** 契约断言使用的另一服务器名 —— 用于验证服务器隔离。 */
    public static final String OTHER_SERVER_NAME = "contract-other-mcp-server";

    /** 契约断言使用的版本号。 */
    public static final String VERSION = "1.0.0";

    /** 契约断言使用的另一版本号。 */
    public static final String OTHER_VERSION = "2.0.0";

    /** 契约断言使用的端点。 */
    public static final String ENDPOINT = "https://higress.example.com/mcp/contract";

    /** 命名空间前缀。 */
    public static final String NAMESPACE = "contract.ns.";

    private McpRegistryContract() {
    }

    /**
     * 执行全部 MCP 注册中心契约断言。
     *
     * @param registryFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<McpRegistryPort> registryFactory) {
        assertThat(registryFactory).as("实现工厂不能为空").isNotNull();
        registeredServerCanBeFound(registryFactory);
        registrationIsIdempotentAndPreservesFirstRegisteredAt(registryFactory);
        deregistrationRemovesTheServer(registryFactory);
        deregistrationIsIdempotent(registryFactory);
        serversAreIsolatedFromEachOther(registryFactory);
        toolsAreDiscoveredWithNamespacePrefix(registryFactory);
        invalidToolSchemaIsRejectedAtContractLayer(registryFactory);
        blankArgumentsAreRejected(registryFactory);
        degradationStateIsDeclared(registryFactory);
        emptyRegistryListsNothing(registryFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations).as("实现清单不能为空").isNotEmpty();
        assertThat(implementations.stream().filter(Implementation::declaresDegradation).toList())
                .as("实现清单中必须至少有一个降级实现 —— 否则注册中心不可用时平台将直接失败")
                .isNotEmpty();
        assertThat(implementations.stream().filter(i -> !i.declaresDegradation()).toList())
                .as("实现清单中必须至少有一个非降级实现 —— 否则降级与非降级无从区分")
                .isNotEmpty();
    }

    /**
     * 一条实现清单条目。
     *
     * @param name            实现名称；用于断言失败时定位
     * @param registryFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<McpRegistryPort> registryFactory) {

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(registryFactory.get().capability()
                    .attribute(McpRegistryPort.DEGRADED).orElse(null));
        }
    }

    /**
     * 注册后的服务器必须能被查找。
     *
     * @param registryFactory 实现工厂
     */
    public static void registeredServerCanBeFound(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        RegisteredMcpServer registered = registry.registerServer(registration(SERVER_NAME, VERSION));

        assertThat(registered.serverName()).isEqualTo(SERVER_NAME);
        assertThat(registered.version()).isEqualTo(VERSION);
        assertThat(registered.endpoint()).isEqualTo(ENDPOINT);
        assertThat(registered.registeredAt()).isNotNull();
        assertThat(registered.updatedAt()).isNotNull();

        Optional<RegisteredMcpServer> found = registry.findServer(SERVER_NAME, VERSION);
        assertThat(found).as("注册后的服务器必须能被查找").isPresent();
        assertThat(found.get().tools()).hasSize(2);
        assertThat(registry.listServers()).hasSize(1);
    }

    /**
     * 重复注册同一 (serverName, version) 必须更新而非报错，且保留首次注册时刻。
     *
     * @param registryFactory 实现工厂
     */
    public static void registrationIsIdempotentAndPreservesFirstRegisteredAt(
            Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        RegisteredMcpServer first = registry.registerServer(registration(SERVER_NAME, VERSION));

        assertThatCode(() -> registry.registerServer(registration(SERVER_NAME, VERSION)))
                .as("重复注册不得抛异常 —— 服务重启后以相同标识重新注册是常态")
                .doesNotThrowAnyException();

        assertThat(registry.listServers()).as("重复注册不得产生重复条目").hasSize(1);
        RegisteredMcpServer after = registry.findServer(SERVER_NAME, VERSION).orElseThrow();
        assertThat(after.registeredAt())
                .as("幂等更新必须保留首次注册时刻 —— 否则审计轨迹会漂移")
                .isEqualTo(first.registeredAt());
    }

    /**
     * 注销后服务器不得再被找到。
     *
     * @param registryFactory 实现工厂
     */
    public static void deregistrationRemovesTheServer(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        registry.registerServer(registration(SERVER_NAME, VERSION));

        registry.deregisterServer(SERVER_NAME, VERSION);

        assertThat(registry.findServer(SERVER_NAME, VERSION))
                .as("注销后的服务器不得再被找到").isEmpty();
        assertThat(registry.listServers()).isEmpty();
    }

    /**
     * 注销不存在的服务器不得抛异常。
     *
     * @param registryFactory 实现工厂
     */
    public static void deregistrationIsIdempotent(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        assertThatCode(() -> registry.deregisterServer(SERVER_NAME, VERSION))
                .as("注销不存在的服务器不得抛异常 —— 清理路径不能被已死的条目卡住")
                .doesNotThrowAnyException();
    }

    /**
     * 服务器之间必须互相隔离（按名+版本）。
     *
     * @param registryFactory 实现工厂
     */
    public static void serversAreIsolatedFromEachOther(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        registry.registerServer(registration(SERVER_NAME, VERSION));

        assertThat(registry.findServer(OTHER_SERVER_NAME, VERSION)).isEmpty();
        assertThat(registry.findServer(SERVER_NAME, OTHER_VERSION)).isEmpty();
    }

    /**
     * 工具发现必须带命名空间前缀，且与工具清单一致。
     *
     * @param registryFactory 实现工厂
     */
    public static void toolsAreDiscoveredWithNamespacePrefix(
            Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        registry.registerServer(registration(SERVER_NAME, VERSION));

        List<McpToolDescriptor> tools = registry.discoverTools();

        assertThat(tools).hasSize(2);
        assertThat(tools.get(0).qualifiedName()).isEqualTo(NAMESPACE + "query_order");
        assertThat(tools.get(0).invocationName()).isEqualTo(NAMESPACE + "query_order");
        assertThat(tools.get(0).serverName()).isEqualTo(SERVER_NAME);
        assertThat(tools.get(1).qualifiedName()).isEqualTo(NAMESPACE + "cancel_order");
    }

    /**
     * 非法工具 Schema 必须在注册请求构造期即被拒绝。
     *
     * @param registryFactory 实现工厂
     */
    public static void invalidToolSchemaIsRejectedAtContractLayer(
            Supplier<McpRegistryPort> registryFactory) {
        McpServerToolDefinition bad = new McpServerToolDefinition(
                "bad_tool", "坏定义", Map.of("type", "string"));
        assertThatThrownBy(() -> new McpServerRegistration(
                        SERVER_NAME, "描述", ENDPOINT, VERSION, NAMESPACE, List.of(bad), Map.of()))
                .as("非 object 型参数 Schema 必须在契约层被拒绝")
                .isInstanceOf(IllegalArgumentException.class);

        McpServerToolDefinition noProperties = new McpServerToolDefinition(
                "bad_tool", "坏定义", Map.of("type", "object"));
        assertThatThrownBy(() -> new McpServerRegistration(
                        SERVER_NAME, "描述", ENDPOINT, VERSION, NAMESPACE,
                        List.of(noProperties), Map.of()))
                .as("缺少 properties 的参数 Schema 必须在契约层被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 空白参数必须被拒绝。
     *
     * @param registryFactory 实现工厂
     */
    public static void blankArgumentsAreRejected(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        assertThatThrownBy(() -> registry.findServer("  ", VERSION))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.deregisterServer(SERVER_NAME, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.registerServer(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 降级标记必须被声明。
     *
     * @param registryFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        String degraded = registry.capability().attribute(McpRegistryPort.DEGRADED).orElse(null);
        assertThat(degraded).as("降级标记必须被声明").isNotNull();
        assertThat(degraded).as("降级标记的取值必须是 true 或 false").isIn("true", "false");
    }

    /**
     * 空注册表列举与发现必须返回空而非报错。
     *
     * @param registryFactory 实现工厂
     */
    public static void emptyRegistryListsNothing(Supplier<McpRegistryPort> registryFactory) {
        McpRegistryPort registry = registryFactory.get();
        assertThat(registry.listServers()).isEmpty();
        assertThat(registry.discoverTools()).isEmpty();
    }

    /**
     * 构造契约测试用的注册请求（含两个合法 object 型工具）。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @return 注册请求
     */
    public static McpServerRegistration registration(String serverName, String version) {
        McpServerToolDefinition query = new McpServerToolDefinition(
                "query_order", "按号查询订单",
                Map.of("type", "object",
                        "properties", Map.of("orderId", Map.of("type", "string")),
                        "required", List.of("orderId")));
        McpServerToolDefinition cancel = new McpServerToolDefinition(
                "cancel_order", "取消订单",
                Map.of("type", "object",
                        "properties", Map.of("orderId", Map.of("type", "string"))));
        return new McpServerRegistration(
                serverName, "契约测试服务器", ENDPOINT, version, NAMESPACE,
                List.of(query, cancel), Map.of("owner", "contract"));
    }
}
