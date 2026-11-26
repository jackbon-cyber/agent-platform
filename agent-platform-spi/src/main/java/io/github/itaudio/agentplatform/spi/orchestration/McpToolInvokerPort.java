package io.github.itaudio.agentplatform.spi.orchestration;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具调用端口 —— 第 9 层的可插拔边界。
 *
 * <p><b>与既有 {@link McpToolInvoker} 的关系 —— 这是收敛，不是新增一套</b>：
 * <ul>
 *   <li>{@code McpToolInvoker} —— <b>受控调用入口</b>：
 *       权限策略 → 限流 → 实际调用 → 审计，四件事绑在一起，
 *       目的是<b>杜绝旁路</b>（不能出现「走了审计但没走限流」的路径）；</li>
 *   <li>本端口 —— <b>可插拔的调用能力</b>：
 *       回答「有哪些工具、参数对不对、调用的超时是多少、结果长什么样」。</li>
 * </ul>
 *
 * <p><b>为什么本端口继承 {@code McpToolInvoker} 而不是另起一套</b>：
 * tasks.md 3.6.3 明写「<b>收敛既有 {@code McpClient} 的语义</b>，
 * 不重复定义第二套 MCP 会话契约」。
 * 另起一套 MCP 调用契约，
 * 就会同时存在「{@code McpToolInvoker}」与「MCP 调用端口」两个入口 ——
 * 于是「哪个才是受控路径」无从回答，权限与限流就可以被绕开。
 * 继承让本端口<b>同时</b>具备受控调用语义，
 * 而「工具发现 / 参数校验 / 超时 / 结果归一」这四件新东西
 * 以<b>默认方法</b>叠加上去。
 *
 * <p><b>为什么用默认方法而不是抽象方法</b>：
 * 既有实现 {@code McpToolGateway}（core 层）已经实现了 {@code McpToolInvoker}
 * 的两个方法。若本端口用抽象方法，
 * 那个实现类就<b>无法</b>直接充当本端口的实现，
 * 只能再包一层 —— 那正是「第二套契约」的形态。
 * 默认方法让既有实现<b>零改动</b>即可满足本端口，
 * 新能力由新实现按需覆盖。
 *
 * <p><b>为什么参数校验是端口职责</b>：
 * 「参数对不对」是<b>调用前</b>就该回答的问题，
 * 而 MCP 服务器对参数校验通常很宽松（约定优于校验）。
 * 不在平台侧校验，错误就只能在执行到一半时才暴露。
 *
 * <p><b>零技术栈</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何 MCP SDK 类型、HTTP 客户端类型或子进程类型。
 */
public interface McpToolInvokerPort extends McpToolInvoker, CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "orchestration.mcp";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持调用超时。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String SUPPORTS_TIMEOUT = "supportsTimeout";

    /**
     * 返回本实现的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识。
     *
     * <p><b>为什么是默认方法而不是抽象方法</b>：
     * 既有 {@link McpToolInvoker} 实现没有「标识」这一概念，
     * 抽象方法会迫使它们<b>全部改动</b>才能满足本端口 ——
     * 那正是「新增一个端口却让既有实现集体返工」的形态。
     * 默认方法给出中性取值，既有实现零改动。
     *
     * @return 实现标识
     */
    default String id() {
        return getClass().getSimpleName();
    }

    /**
     * 发现可用工具。
     *
     * <p><b>为什么与 {@link #tools()} 分开</b>：
     * {@code tools()} 是<b>已注册</b>的工具清单（受控入口的产物），
     * 而本方法是<b>发现</b>——向下游服务器列举它提供的工具。
     * 两者时机不同：注册在装配期，发现可能按需触发。
     *
     * @return 工具描述列表；无可用工具时返回空列表
     * @throws McpToolInvokerException 发现失败时抛出（错误须可定位）
     */
    default List<McpToolDescriptor> discoverTools() {
        return tools();
    }

    /**
     * 校验调用参数是否满足工具要求。
     *
     * <p><b>默认实现不做校验</b>：本端口的默认行为退化为
     * 「参数合法」—— 那是<b>最宽松</b>的判定，
     * 与既有 {@code McpToolInvoker} 实现的现状一致，
     * 不给既有实现强加新约束。
     * 真正做校验的实现覆盖本方法。
     *
     * @param qualifiedName 工具的调用名（带命名空间前缀）；不可为空白
     * @param arguments     调用参数；无参数时传空映射
     * @return 校验结果；不可为 {@code null}
     * @throws IllegalArgumentException 调用名为空白时抛出
     */
    default McpArgumentValidation validateArguments(
            String qualifiedName, Map<String, Object> arguments) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        return McpArgumentValidation.accepted(qualifiedName);
    }

    /**
     * 以指定超时调用一个工具。
     *
     * <p><b>默认实现退化为无超时调用</b>：
     * 既有实现的 {@code invoke} 没有超时参数，
     * 默认实现直接转调它 —— 不给既有实现强加新约束。
     * 支持超时的实现覆盖本方法。
     *
     * @param qualifiedName 工具的调用名（带命名空间前缀）；不可为空白
     * @param arguments     调用参数；无参数时传空映射
     * @param timeout       调用超时；不可为 {@code null}
     * @return 调用结果；不可为 {@code null}
     * @throws IllegalArgumentException 调用名为空白或超时为 {@code null} 时抛出
     * @throws McpToolInvokerException 调用失败时抛出（错误须可定位）
     */
    default McpToolResult invoke(
            String qualifiedName, Map<String, Object> arguments, Duration timeout) {
        if (timeout == null) {
            throw new IllegalArgumentException("MCP 工具调用超时不能为空");
        }
        return invoke(qualifiedName, arguments);
    }

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>默认实现返回空能力集</b>：
     * {@code McpToolInvoker} 既有实现没有能力声明这一概念，
     * 默认实现不凭空捏造 —— 谎报能力会让装配期校验失去意义。
     *
     * @return 能力维度
     */
    default PortCapability capability() {
        return PortCapability.of();
    }

    /**
     * MCP 工具调用端口的失败异常。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class McpToolInvokerException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明工具与原因）
         */
        public McpToolInvokerException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public McpToolInvokerException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
