package io.github.itaudio.agentplatform.adapter.mcp;

import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpClientFactory;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import java.util.Set;

/**
 * 默认的 MCP 客户端工厂 —— 按传输方式产出对应的客户端实现。
 *
 * <p><b>覆盖两种传输方式</b>（spec 要求「平台 SHALL 支持至少两种传输方式」）：
 * <ul>
 *   <li>{@link McpTransport#STREAMABLE_HTTP} 与 {@link McpTransport#SSE}
 *       → {@link HttpMcpClient}（JSON-RPC over HTTP，SSE 按事件帧解析）；</li>
 *   <li>{@link McpTransport#STDIO} → {@link StdioMcpClient}（子进程标准输入输出）。</li>
 * </ul>
 *
 * <p><b>为什么 HTTP 与 SSE 共用一个实现</b>：两者都是「请求经 HTTP 发出、
 * 响应体承载 JSON-RPC 消息」，差别只在响应体是单个 JSON 还是 SSE 帧序列 ——
 * 为这点差别复制一份协议实现，只会让两处实现漂移。
 * 帧解析的差异集中在 {@link HttpMcpClient} 的一处分支里。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与平台契约类型。
 */
public final class DefaultMcpClientFactory implements McpClientFactory {

    /** 本工厂支持的传输方式。 */
    public static final Set<McpTransport> SUPPORTED_TRANSPORTS =
            Set.of(McpTransport.STREAMABLE_HTTP, McpTransport.SSE, McpTransport.STDIO);

    /** JSON 编解码器。 */
    private final McpJsonCodec codec;

    /**
     * 以默认编解码器创建。
     */
    public DefaultMcpClientFactory() {
        this(new JacksonMcpJsonCodec());
    }

    /**
     * 以指定编解码器创建。
     *
     * @param codec JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 编解码器为 {@code null} 时抛出
     */
    public DefaultMcpClientFactory(McpJsonCodec codec) {
        if (codec == null) {
            throw new IllegalArgumentException("MCP JSON 编解码器不能为空");
        }
        this.codec = codec;
    }

    @Override
    public McpClient create(McpServerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("MCP 服务器声明不能为空");
        }
        McpTransport transport = spec.transport();
        if (transport == null) {
            throw new IllegalArgumentException("MCP 服务器 " + spec.name() + " 的传输方式不能为空");
        }
        return switch (transport) {
            case STREAMABLE_HTTP, SSE -> new HttpMcpClient(spec.name(), codec);
            case STDIO -> new StdioMcpClient(spec.name(), codec);
        };
    }

    @Override
    public Set<McpTransport> supportedTransports() {
        return SUPPORTED_TRANSPORTS;
    }
}
