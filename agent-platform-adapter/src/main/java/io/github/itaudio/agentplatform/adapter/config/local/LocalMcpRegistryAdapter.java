package io.github.itaudio.agentplatform.adapter.config.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * 本地 MCP 注册表 —— MCP 注册中心端口的<b>降级实现</b>。
 *
 * <p>Nacos 不可用时工具目录登记在本进程内，平台仍可完成工具发现；
 * {@link #capability()} 如实声明 {@code degraded=true}，降级因此不静默。
 * 代价是多实例下各进程目录可能不一致 —— 与既有实例注册表降级同一取舍。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalMcpRegistryAdapter implements McpRegistryPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_MCP_REGISTRY_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = McpRegistryPort.PORT_ID;

    /** 「服务器名+版本」→ 服务器描述。 */
    private final ConcurrentMap<String, RegisteredMcpServer> servers = new ConcurrentHashMap<>();

    /** 时刻来源（便于测试确定性）。 */
    private final Supplier<Instant> clock;

    /**
     * 以系统时钟构造。
     */
    public LocalMcpRegistryAdapter() {
        this(Instant::now);
    }

    /**
     * 以自定义时钟构造。
     *
     * @param clock 时刻来源；不可为 {@code null}
     */
    public LocalMcpRegistryAdapter(Supplier<Instant> clock) {
        if (clock == null) {
            throw new IllegalArgumentException("时钟来源不能为空");
        }
        this.clock = clock;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public RegisteredMcpServer registerServer(McpServerRegistration registration) {
        if (registration == null) {
            throw new IllegalArgumentException("MCP 服务器注册请求不能为空");
        }
        String key = keyOf(registration.serverName(), registration.version());
        Instant now = clock.get();
        RegisteredMcpServer[] holder = new RegisteredMcpServer[1];
        // compute 保证「保留首次注册时刻、刷新更新时刻」的幂等更新原子完成。
        servers.compute(key, (ignored, existing) -> {
            RegisteredMcpServer created = new RegisteredMcpServer(
                    registration.serverName(),
                    registration.description(),
                    registration.endpoint(),
                    registration.version(),
                    registration.namespace(),
                    registration.tools(),
                    registration.metadata(),
                    existing == null ? now : existing.registeredAt(),
                    now);
            holder[0] = created;
            return created;
        });
        return holder[0];
    }

    @Override
    public void deregisterServer(String serverName, String version) {
        requireBoth(serverName, version);
        servers.remove(keyOf(serverName.trim(), version.trim()));
    }

    @Override
    public Optional<RegisteredMcpServer> findServer(String serverName, String version) {
        requireBoth(serverName, version);
        return Optional.ofNullable(servers.get(keyOf(serverName.trim(), version.trim())));
    }

    @Override
    public List<RegisteredMcpServer> listServers() {
        List<RegisteredMcpServer> all = new ArrayList<>(servers.values());
        all.sort(Comparator.comparing(RegisteredMcpServer::serverName)
                .thenComparing(RegisteredMcpServer::version));
        return List.copyOf(all);
    }

    @Override
    public List<McpToolDescriptor> discoverTools() {
        List<McpToolDescriptor> descriptors = new ArrayList<>();
        for (RegisteredMcpServer server : listServers()) {
            descriptors.addAll(server.toolDescriptors());
        }
        return List.copyOf(descriptors);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "true"));
    }

    /**
     * 构造索引键。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @return 索引键
     */
    static String keyOf(String serverName, String version) {
        return serverName + "/" + version;
    }

    /**
     * 校验成对参数非空白。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @throws IllegalArgumentException 任一为空白时抛出
     */
    private static void requireBoth(String serverName, String version) {
        if (serverName == null || serverName.isBlank()) {
            throw new IllegalArgumentException("MCP 服务器名不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("MCP 服务版本不能为空");
        }
    }
}
