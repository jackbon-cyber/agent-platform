package io.github.itaudio.agentplatform.spi.mcp;

import java.util.Locale;
import java.util.Set;

/**
 * MCP 传输方式枚举 —— 平台与外部 MCP 服务器之间的通信形态。
 *
 * <p><b>为什么是契约</b>：传输方式决定「怎么连」「怎么发消息」，
 * 是平台侧与实现侧共享的语义 —— 用户在智能体定义里写
 * {@code transport: STREAMABLE_HTTP} 时，写的就是本枚举的取值。
 * 若枚举散落在各实现里，用户写配置就会落空。
 *
 * <p><b>取值与 schema 逐字一致</b>：本枚举的取值集合与
 * {@code CapabilityConfigSchema} 中 {@code mcp.client.transport} /
 * {@code mcp.server.transport} 的枚举取值<b>完全相同</b> ——
 * 两处若不一致，装配期解析必然匹配不上任何传输实现。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型，不出现任何 MCP SDK / HTTP 客户端类型。
 */
public enum McpTransport {

    /** 可流式 HTTP 传输 —— 请求与响应都经 HTTP，响应体为 JSON-RPC 消息流。 */
    STREAMABLE_HTTP,

    /** 服务器事件传输 —— 经 HTTP 建立长连接，事件以 SSE 帧下发。 */
    SSE,

    /** 标准输入输出传输 —— 平台以子进程启动服务器，经其标准输入输出通信。 */
    STDIO;

    /**
     * 本传输方式是否为「需要在本进程内启动子进程」的形态。
     *
     * <p><b>用途是能力层的语义判断</b>：{@code STDIO} 需要启动命令，
     * 其余两种需要地址 —— 二者在声明校验上是不同的要求。
     *
     * @return 是 {@code STDIO} 返回 {@code true}
     */
    public boolean processLocal() {
        return this == STDIO;
    }

    /**
     * 把配置中的传输方式取值解析为枚举。
     *
     * <p>大小写不敏感，允许首尾空白。
     *
     * @param raw 原始取值
     * @return 传输方式
     * @throws IllegalArgumentException 取值为空或不在合法集合内时抛出，
     *         异常消息包含合法取值集合
     */
    public static McpTransport parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "MCP 传输方式取值不能为空，合法取值: " + legalValues());
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (McpTransport transport : values()) {
            if (transport.name().equals(normalized)) {
                return transport;
            }
        }
        throw new IllegalArgumentException(
                "MCP 传输方式取值非法: " + raw + "，合法取值: " + legalValues());
    }

    /**
     * 返回合法取值的可读集合（用于错误消息与 schema 对齐说明）。
     *
     * @return 合法取值集合
     */
    public static Set<String> legalValues() {
        return java.util.Arrays.stream(values())
                .map(Enum::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
