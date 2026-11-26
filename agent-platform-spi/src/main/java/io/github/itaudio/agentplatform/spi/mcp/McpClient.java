package io.github.itaudio.agentplatform.spi.mcp;

import java.util.List;
import java.util.Map;

/**
 * MCP 客户端契约 —— 与外部 MCP 服务器建立连接、列举工具与调用工具。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何 MCP SDK 类型、HTTP 客户端类型或子进程类型。
 * 换传输实现（HTTP ↔ SSE ↔ STDIO）只换一个实现类，
 * 契约、能力与智能体定义均不变。
 *
 * <p><b>连接在装配期建立</b>：{@link #connect(McpServerSpec)} 由能力在
 * {@code apply} 阶段调用；连接失败时实现 SHALL 抛出
 * {@link McpClientException}，由能力按「必需 / 非必需」处置。
 *
 * <p><b>工具名以带前缀的形式返回</b>：{@link #listTools()} 返回的
 * {@link McpToolDescriptor#qualifiedName()} 已经是<b>平台调用名</b>
 * （带命名空间前缀）—— 契约层保证「调用时使用带前缀的名称」，
 * 而不只是让某个实现碰巧这么做。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public interface McpClient {

    /**
     * 返回本客户端所连服务器的名称。
     *
     * @return 服务器名称；不可为空白
     */
    String serverName();

    /**
     * 建立到指定服务器的连接。
     *
     * <p>实现 SHALL 在返回前完成协议初始化握手；
     * 初始化超时 SHALL 以 {@link McpClientException} 报出。
     *
     * @param spec 服务器声明；不可为 {@code null}
     * @throws McpClientException 连接失败或初始化超时时抛出，
     *         异常消息 SHALL 指明是哪个服务器失败
     */
    void connect(McpServerSpec spec);

    /**
     * 列举该服务器提供的全部工具。
     *
     * @return 工具描述列表；无工具时返回空列表
     * @throws McpClientException 未连接或列举失败时抛出
     */
    List<McpToolDescriptor> listTools();

    /**
     * 调用一个工具。
     *
     * @param qualifiedName 工具的<b>调用名</b>（带命名空间前缀）
     * @param arguments     调用参数；无参数时传空映射
     * @return 工具执行结果
     * @throws McpClientException 未连接、工具不存在或调用失败时抛出
     */
    McpToolResult invoke(String qualifiedName, Map<String, Object> arguments);

    /**
     * 关闭连接并释放资源。
     *
     * <p>实现 SHALL 幂等：重复关闭不抛异常。
     */
    void close();

    /**
     * MCP 客户端的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：连接失败 SHALL 返回<b>可定位</b>的错误，
     * 且调用方（能力）需要区分「连接失败」与「工具调用失败」——
     * 前者按「必需 / 非必需」处置，后者记审计并把错误返回给模型。
     * 若异常类型是某个技术栈的异常类型，这层判断就只能靠猜。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class McpClientException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明服务器、操作与原因）
         */
        public McpClientException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public McpClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
