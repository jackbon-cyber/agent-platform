package io.github.itaudio.agentplatform.spi.mcp;

/**
 * MCP 客户端工厂 —— 按传输方式产出 {@link McpClient} 实现。
 *
 * <p><b>为什么是契约</b>：core 的能力需要「按服务器声明的传输方式得到一个客户端」，
 * 但 core 不得依赖任何传输实现（HTTP 客户端类型、子进程类型都不该出现在 core）。
 * 工厂把「选哪种实现」这件事交给部署侧 ——
 * core 只说「给我一个能连这台服务器的客户端」。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public interface McpClientFactory {

    /**
     * 创建一个 MCP 客户端实现。
     *
     * <p>实现 SHALL 按 {@link McpServerSpec#transport()} 选择对应的传输实现。
     *
     * @param spec 服务器声明；不可为 {@code null}
     * @return 客户端实现；不可为 {@code null}
     * @throws IllegalArgumentException 声明为 {@code null} 时抛出
     * @throws McpClient.McpClientException 该传输方式不受支持时抛出
     */
    McpClient create(McpServerSpec spec);

    /**
     * 返回本工厂支持的传输方式集合。
     *
     * @return 支持的传输方式集合
     */
    java.util.Set<McpTransport> supportedTransports();
}
