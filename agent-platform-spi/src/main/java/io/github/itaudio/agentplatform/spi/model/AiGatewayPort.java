package io.github.itaudio.agentplatform.spi.model;

import java.util.List;

/**
 * AI 网关端口 —— 第 8 层的可插拔边界。
 *
 * <p><b>网关只做编排，不做实现</b>：它持有若干 {@link ModelProviderPort}，
 * 按降级链顺序路由到具体提供方。
 * 网关<b>不认识任何厂商</b> —— 降级链是「提供方标识的列表」，
 * 具体实例由装配期注入，因此新增提供方不需要改任何调度代码。
 *
 * <p><b>降级链顺序可配置</b>：{@link #route(ModelRequest, List)} 的降级链参数
 * 由调用方（部署配置或智能体定义）给出，
 * 顺序即优先级，链上每个标识都会被尝试。
 *
 * <p><b>失败必须可诊断</b>：链上全部提供方都失败时抛出的异常
 * SHALL 指明<b>每一个被尝试过的提供方</b>，而不只是最后一个 ——
 * 只报最后一个会让排障者误判为「只有那一个提供方有问题」。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface AiGatewayPort {

    /**
     * 按降级链路由一次补全请求。
     *
     * <p>实现必须：
     * <ul>
     *   <li>按降级链顺序逐个尝试提供方；</li>
     *   <li>提供方 {@link ModelProviderPort#available()} 为 {@code false}
     *       或补全过程抛异常时，<b>切换到链上下一个提供方</b>；</li>
     *   <li>全部尝试失败时抛出 {@link AiGatewayException}，
     *       消息中指明<b>全部被尝试过的提供方</b>。</li>
     * </ul>
     *
     * @param request       补全请求；不可为 {@code null}
     * @param fallbackChain 降级链（提供方标识序列）；不可为 {@code null}。
     *                      空链意味着没有可尝试的提供方 —— 此时 SHALL 失败而非静默返回
     * @return 补全响应；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws AiGatewayException 链上全部提供方均失败时抛出
     */
    ModelResponse route(ModelRequest request, List<String> fallbackChain);

    /**
     * AI 网关的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：网关失败时必须能区分
     * 「链上提供方都不可用」（可交由调用方决定是否重试）
     * 与「请求本身非法」（重试也无用）。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class AiGatewayException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明被尝试过的提供方与原因）
         */
        public AiGatewayException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public AiGatewayException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
