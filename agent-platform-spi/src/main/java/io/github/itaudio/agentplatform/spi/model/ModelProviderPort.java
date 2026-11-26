package io.github.itaudio.agentplatform.spi.model;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 模型提供方端口 —— 第 7 层的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体模型 SDK 类型（厂商客户端、流式响应对象、
 * 工具调用结构体）。换模型厂商只需换一个实现类，
 * 契约与调用方都不变。
 *
 * <p><b>可用性判定是契约的一部分</b>：{@link #available()} 回答
 * 「这个提供方在当前环境能不能用」，装配期据此决定「选中它」还是
 * 「切到降级实现」—— 降级因此<b>显式可见</b>而不是静默发生。
 *
 * <p><b>能力必须如实声明</b>：{@link #capability()} 中的
 * {@code provider} 与 {@code supportsStreaming} 是装配期比对的对象；
 * 谎报会让装配期校验失去意义。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface ModelProviderPort extends CapabilityAware {

    /** 端口标识 —— 模型提供方的可插拔边界标识。 */
    String PORT_ID = "model.provider";

    /**
     * 能力维度键名 —— 声明本提供方的标识。
     *
     * <p>取值是提供方标识（如 {@code openai-compatible}），
     * 用于装配期记录「实际由谁提供服务」。
     */
    String PROVIDER = "provider";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     *
     * <p><b>为什么指向平台级常量而不是自己定义一个字面量</b>：
     * 降级快照与降级指标都是<b>跨端口</b>的 ——
     * 各端口自带一份字面量，键名迟早漂移，
     * 于是「这个实现是不是降级的」没有统一判据，
     * 装配期与运行期各认一套，降级事实就在快照里被漏记。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明是否支持流式补全。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 当前契约只承载非流式补全，因此本批次的所有实现都声明 {@code "false"} ——
     * 谎称支持会让调用方发起流式调用却拿不到流式结果。
     */
    String SUPPORTS_STREAMING = "supportsStreaming";

    /**
     * 返回本提供方的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义里不出现本标识；提供方由部署配置决定。
     *
     * @return 提供方标识；不可为空白
     */
    String id();

    /**
     * 判断本提供方在当前环境是否可用。
     *
     * <p>spec 要求「声明了不可用的提供方 → 装配期失败并指明提供方不可用，
     * SHALL NOT 静默回退」。可用性判定因此必须<b>在装配期</b>发生，
     * 由能力在 {@code validate} 中调用本方法。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 执行一次对话补全。
     *
     * <p>实现必须把返回响应中的 <b>token 用量如实读出</b>：
     * 用量非零时不得丢弃为 0 —— 成本计量依赖它。
     *
     * @param request 补全请求；不可为 {@code null}
     * @return 补全响应；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws ModelProviderException 补全失败时抛出（错误须可定位）
     */
    ModelResponse complete(ModelRequest request);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 模型提供方的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：补全失败 SHALL 返回<b>可定位</b>的错误，
     * 而网关需要靠异常类型区分「可降级失败」与「致命错误」。
     * 若异常类型是某个厂商 SDK 的异常，契约里就会出现技术栈类型，
     * 且「哪些错误可以降级」将无从判断。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class ModelProviderException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明提供方、模型与原因）
         */
        public ModelProviderException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public ModelProviderException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
