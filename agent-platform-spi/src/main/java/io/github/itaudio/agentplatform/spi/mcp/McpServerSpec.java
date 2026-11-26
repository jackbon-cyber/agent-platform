package io.github.itaudio.agentplatform.spi.mcp;

import java.util.Map;

/**
 * 外部 MCP 服务器的声明 —— 地址、传输方式、命名空间与连接参数。
 *
 * <p><b>为什么是契约</b>：spec 要求「智能体定义 SHALL 能声明外部 MCP 服务器，
 * 包含服务器名称、传输方式、地址或启动命令、环境变量、请求头、超时与初始化超时」。
 * 这份声明是平台侧能力与各传输实现之间<b>唯一的共享约定</b> ——
 * 换传输实现只换实现类，声明对象与调用方不变。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本 record 的字段只用 JDK 类型
 * —— {@link String}、{@link Map}、{@link McpTransport}。
 * 不出现任何 MCP SDK 类型、HTTP 客户端类型、子进程类型。
 *
 * <p><b>「必需」是平台语义</b>：{@link #required()} 为 {@code true} 时，
 * 该服务器连接失败 SHALL 使装配失败并指明是哪个服务器；
 * 为 {@code false} 时连接失败被记录并按配置继续。
 */
public record McpServerSpec(
        String name,
        String endpoint,
        McpTransport transport,
        boolean required,
        String namespace,
        Map<String, String> environment,
        Map<String, String> headers,
        Long timeoutMillis,
        Long initializationTimeoutMillis) {

    /** 命名空间缺省值 —— 不加前缀。 */
    public static final String DEFAULT_NAMESPACE = "";

    /**
     * 规范化构造：必填字段校验，缺省值补齐，映射冻结。
     *
     * @throws IllegalArgumentException 服务器名为空、传输方式为 {@code null}，
     *         或传输方式为 {@code STDIO} 却未给出启动命令（地址）时抛出
     */
    public McpServerSpec {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("MCP 服务器名称不能为空");
        }
        name = name.trim();
        if (transport == null) {
            throw new IllegalArgumentException("MCP 服务器 " + name + " 的传输方式不能为空");
        }
        // STDIO 传输以子进程方式启动服务器，命令是它的「地址」；
        // 其余传输必须有地址。两者的声明要求不同，故在此校验。
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException(
                    "MCP 服务器 " + name + " 缺少" + (transport.processLocal() ? "启动命令" : "服务器地址"));
        }
        endpoint = endpoint.trim();
        namespace = namespace == null ? DEFAULT_NAMESPACE : namespace.trim();
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    /**
     * 构造一个使用默认超时、不要求命名空间前缀的服务器声明。
     *
     * @param name      服务器名称
     * @param endpoint  服务器地址（{@code STDIO} 时为启动命令）
     * @param transport 传输方式
     * @param required  是否必需
     * @return 服务器声明
     */
    public static McpServerSpec of(
            String name, String endpoint, McpTransport transport, boolean required) {
        return new McpServerSpec(
                name, endpoint, transport, required, DEFAULT_NAMESPACE,
                Map.of(), Map.of(), null, null);
    }

    /**
     * 返回该服务器是否声明了命名空间前缀。
     *
     * @return 声明了非空前缀返回 {@code true}
     */
    public boolean hasNamespace() {
        return namespace != null && !namespace.isEmpty();
    }

    /**
     * 返回该服务器的连接是否必需。
     *
     * @return 必需返回 {@code true}
     */
    public boolean isRequired() {
        return required;
    }
}
