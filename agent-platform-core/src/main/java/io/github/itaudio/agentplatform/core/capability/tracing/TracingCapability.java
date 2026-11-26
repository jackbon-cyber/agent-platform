package io.github.itaudio.agentplatform.core.capability.tracing;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 追踪能力（{@code tracing}）—— 全链路追踪与可观测性。
 *
 * <p><b>职责边界（R-T4-2 / R-T4-3）</b>：
 * <ul>
 *   <li><b>框架已做的</b>：三层链路（智能体调用 / 模型调用 / 工具执行）
 *       的真实 span 与完整父子关系、GenAI 语义约定的 token 属性，
 *       由框架的 OTel 中间件产出。平台<b>不重复实现</b>。</li>
 *   <li><b>平台补齐的</b>：三个框架无从得知的平台侧属性
 *       （{@code agent.tenant_id} / {@code agent.spec_version} /
 *       {@code agent.capabilities}），以及会话级回放投影、运行指标、会话事件流。</li>
 * </ul>
 *
 * <p><b>平台属性的自动产出（R-T4-F3）</b>：本能力在装配期即从
 * {@link CapabilityContext#tenantId()}、spec 的定义版本与
 * 已装配能力集合构造出平台侧属性，并持有它们 ——
 * 运行期构造 {@link TraceRecord} 时直接引用，无需手工逐处拼装。
 *
 * <p><b>导出后端与启停开关真实生效（R-T4-F11）</b>：
 * <ul>
 *   <li>{@code exporter=NONE} —— <b>完全不挂载</b>追踪中间件，
 *       实现「无追踪配置时的零开销」；</li>
 *   <li>{@code exporter=OTLP} / {@code CONSOLE} —— 挂载框架追踪中间件；</li>
 *   <li>{@code enabled=0} —— 同样不挂载中间件（显式关闭追踪）。</li>
 * </ul>
 *
 * <p><b>关于「采样率」（Minor-3）</b>：框架的追踪中间件只有无参构造器，
 * 平台<b>无法</b>把采样率数值传递给框架 —— 因此平台侧不存在
 * 「按比例抽样」的真实能力。此前的配置键 {@code sampleRatio} 名不副实：
 * {@code 0.5} 与 {@code 1.0} 的行为完全相同（都只是「挂载」）。
 * 故该键改名为 {@code enabled}，其语义如实为
 * <b>「当前仅区分 0 与非 0」</b>：{@code 0} 表示关闭追踪，
 * 任何非 0 值表示开启。
 * 真正的比例采样需框架侧支持采样率入参后再引入，届时另立配置键。
 *
 * <p><b>提示词</b>：不贡献提示词片段 —— 追踪是运行期观测，
 * 不是给模型看的上下文。
 */
public final class TracingCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "tracing";

    /** 配置键：导出后端。 */
    public static final String CONFIG_EXPORTER = "exporter";

    /** 配置键：追踪启停开关（数值型，0 关闭、非 0 开启）。 */
    public static final String CONFIG_ENABLED = "enabled";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code tracing} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     *
     * <p><b>这里刻意没有 {@code sampleRatio}</b>：框架的追踪中间件只有无参构造器，
     * 平台无法传递真正的采样率 —— 该键名不副实，已从 schema 中摘除。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(CONFIG_EXPORTER, CONFIG_ENABLED);

    /** 配置值：不导出。 */
    private static final String EXPORTER_NONE = "NONE";

    /** 合法的导出后端集合 —— 与定义模型的能力配置表一致。 */
    private static final Set<String> SUPPORTED_EXPORTERS = Set.of(
            EXPORTER_NONE, "OTLP", "CONSOLE");

    /** 已装配能力标识集合 —— 由装配器填充，供平台属性自动产出使用。 */
    private final Set<String> enabledCapabilities = new LinkedHashSet<>();

    /** 平台侧链路属性；装配后可用。 */
    private volatile Map<String, Object> platformAttributes = Map.of();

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
        String exporter =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_EXPORTER, EXPORTER_NONE);
        if (!SUPPORTED_EXPORTERS.contains(exporter.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EXPORTER + " 取值非法: " + exporter
                            + "，合法取值: " + SUPPORTED_EXPORTERS);
        }
        Double enabled =
                CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_ENABLED);
        if (enabled != null && (enabled < 0.0d || enabled > 1.0d)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_ENABLED
                            + " 必须为 0 到 1 之间的数值");
        }
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);

        // 平台侧属性自动产出（R-T4-F3）：
        // 取值来自租户、spec 版本与已装配能力集合 —— 调用方无需手工拼装。
        this.platformAttributes =
                PlatformTraceAttributes.from(context, enabledCapabilities());

        // 导出后端与启停开关真实生效（R-T4-F11）：
        // 无后端（exporter=NONE）或开关为零时不挂载中间件 —— 真正的零开销。
        if (!tracingEnabled(context)) {
            return;
        }
        platformBuilder.tracing();
    }

    /**
     * 返回平台侧链路属性。
     *
     * <p><b>自动产出</b>：由 {@link #apply} 在装配期从租户、spec 版本与
     * 已装配能力集合构造；运行期构造 {@link TraceRecord} 时直接引用。
     *
     * @return 平台侧链路属性；未装配时为空映射
     */
    public Map<String, Object> platformAttributes() {
        return platformAttributes;
    }

    /**
     * 登记已装配的能力标识。
     *
     * <p>由装配器在能力集合确定后调用，使平台属性中的
     * {@code agent.capabilities} 与实际装配结果一致。
     *
     * @param capabilityIds 已装配的能力标识；可为 {@code null}
     */
    public void enabledCapabilities(Collection<String> capabilityIds) {
        if (capabilityIds == null) {
            return;
        }
        synchronized (this.enabledCapabilities) {
            this.enabledCapabilities.clear();
            this.enabledCapabilities.addAll(capabilityIds);
        }
    }

    /**
     * 返回已装配的能力标识集合。
     *
     * <p><b>保序（Minor-4）</b>：返回的是<b>有序列表</b>，
     * 顺序即装配顺序 —— 内部用 {@link LinkedHashSet} 承载，
     * 但不可用 {@code Set.copyOf} 对外暴露：
     * {@code Set.copyOf} <b>不保证插入顺序</b>
     * （实测 {@code [tracing, memory.shortterm, memory.working, permission]}
     * 会变成 {@code [memory.shortterm, tracing, permission, memory.working]}），
     * 落到 trace 属性后顺序随机，跨运行比对与回放可读性都变差。
     *
     * @return 已装配能力标识列表（按装配顺序）
     */
    public List<String> enabledCapabilities() {
        synchronized (enabledCapabilities) {
            return List.copyOf(new ArrayList<>(enabledCapabilities));
        }
    }

    /**
     * 判定当前配置下是否应挂载追踪中间件。
     *
     * @param context 能力执行上下文
     * @return 是否挂载追踪中间件
     */
    private static boolean tracingEnabled(CapabilityContext context) {
        String exporter =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_EXPORTER, EXPORTER_NONE)
                        .toUpperCase(Locale.ROOT);
        if (EXPORTER_NONE.equals(exporter)) {
            return false;
        }
        Double enabled =
                CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_ENABLED);
        // 开关为零意味着全链路都不采集 —— 不挂载中间件即真正的零开销。
        // 注意：框架的追踪中间件只有无参构造器，平台无法传递真正的采样率，
        // 因此该值当前仅区分 0 与非 0（见类 javadoc 的 Minor-3 说明）。
        return enabled == null || enabled > 0.0d;
    }
}
