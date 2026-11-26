package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import java.util.Set;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;

/**
 * 短期记忆能力（{@code memory.shortterm}）—— 会话内的对话缓冲。
 *
 * <p><b>能力自身提供读写入口（R-T4-F1）</b>：本能力持有并暴露
 * {@link ShortTermMemoryPort} —— 一个<b>框架无关</b>的读写端口
 * （追加消息 / 读取会话上下文 / 按会话隔离）。
 * 调用方经<b>能力</b>取得端口并读写，<b>不</b>经 adapter 门面 ——
 * 否则「能力可用」只是邻居组件的副作用，而非能力自身提供的能力。
 *
 * <p><b>装配期与运行期的分工</b>：
 * <ul>
 *   <li><b>装配期</b>（{@link #apply}）：校验配置、从平台侧构建器取得端口。
 *       此时智能体实例尚不存在，因此能力<b>不</b>向框架状态写入任何内容，
 *       也<b>不</b>贡献提示词片段 —— 短期记忆是「读写通道」而非「提示词来源」，
 *       把对话内容拼进系统提示词会造成重复与泄漏。</li>
 *   <li><b>运行期</b>：端口由平台构建器提供；
 *       框架侧的状态绑定由 adapter 在智能体构建完成后完成 ——
 *       绑定之后，端口才真正指向框架的会话状态载体，
 *       由此读写会话内的对话缓冲。</li>
 * </ul>
 *
 * <p><b>会话隔离</b>：框架按 {@code (userId, sessionId)} 槽位隔离状态，
 * 不同会话的对话缓冲互不可见；端口的每个方法都携带会话标识。
 */
public final class ShortTermMemoryCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "memory.shortterm";

    /** 配置键：上下文消息条数上限。 */
    public static final String CONFIG_MAX_MESSAGES = "maxMessages";

    /** 配置键：上下文 token 上限。 */
    public static final String CONFIG_MAX_TOKENS = "maxTokens";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code memory.shortterm} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费：
     * schema 里多出的键（登记了却从不生效）与此处多出的键（声明了却无处可配）
     * 都会被自动化守护报出。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(CONFIG_MAX_MESSAGES, CONFIG_MAX_TOKENS);

    /** 短期记忆端口；装配前为 {@code null}，装配后为可用的端口实现。 */
    private volatile ShortTermMemoryPort port;

    /** 生效的消息条数上限；装配期按配置刷新。 */
    private volatile Integer maxMessages;

    /** 生效的 token 上限；装配期按配置刷新。 */
    private volatile Integer maxTokens;

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void validate(CapabilityContext context) {
        Integer maxMessages =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_MESSAGES);
        if (maxMessages != null && maxMessages <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_MESSAGES + " 必须为正整数");
        }
        Integer maxTokens =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_TOKENS);
        if (maxTokens != null && maxTokens <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_TOKENS + " 必须为正整数");
        }
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);
        // 端口由平台侧构建器提供 —— 它是框架无关的 SPI 契约，
        // 在智能体就绪后指向真实的框架状态载体。
        // 能力自身持有它，使「能力可用」成为可断言的事实。
        //
        // 限额（maxMessages / maxTokens）是平台策略 —— 在 core 层施加，
        // 不下推到 adapter：换会话载体时限额口径不变。
        Integer configuredMaxMessages =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_MESSAGES);
        Integer configuredMaxTokens =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_TOKENS);
        this.maxMessages = configuredMaxMessages;
        this.maxTokens = configuredMaxTokens;
        this.port = new LimitedShortTermMemoryPort(
                platformBuilder.shortTermMemory(), configuredMaxMessages, configuredMaxTokens);
        // 装配期不改写框架状态 —— 智能体尚未构建，无状态可改。
        // 框架侧的状态绑定由 adapter 在智能体构建完成后完成。
    }

    /**
     * 返回生效的消息条数上限。
     *
     * @return 消息条数上限；未配置时为 {@code null}（不限）
     */
    public Integer maxMessages() {
        return maxMessages;
    }

    /**
     * 返回生效的 token 上限。
     *
     * @return token 上限；未配置时为 {@code null}（不限）
     */
    public Integer maxTokens() {
        return maxTokens;
    }

    /**
     * 返回短期记忆端口。
     *
     * <p><b>可用性</b>：能力经 {@link #apply} 装配后端口即被填充；
     * 未经装配（能力未注册 / 未声明）时返回 {@code null} ——
     * 这正是「移除该能力后端口不可用」的可断言事实。
     *
     * @return 短期记忆端口；未装配时为 {@code null}
     */
    public ShortTermMemoryPort port() {
        return port;
    }
}
