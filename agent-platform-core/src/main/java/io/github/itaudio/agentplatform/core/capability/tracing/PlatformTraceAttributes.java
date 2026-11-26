package io.github.itaudio.agentplatform.core.capability.tracing;

import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台侧链路属性的<b>自动</b>产出器（R-T4-F3）。
 *
 * <p><b>为什么必须有自动路径</b>：平台侧补充的三个属性
 * （{@code agent.tenant_id} / {@code agent.spec_version} / {@code agent.capabilities}）
 * 只有平台掌握 —— 框架无从得知租户、定义版本与已装配能力集合。
 * 若没有自动产出路径，这些属性就只能靠调用方手工构造，
 * 结果是「属性永远为空」或「每个调用点各写一份、彼此漂移」。
 *
 * <p><b>取值来源</b>：
 * <ul>
 *   <li>{@code agent.tenant_id} ← {@link CapabilityContext#tenantId()}；</li>
 *   <li>{@code agent.spec_version} ← spec 的定义版本；</li>
 *   <li>{@code agent.capabilities} ← 已装配能力集合。</li>
 * </ul>
 *
 * <p><b>不重复实现框架的追踪</b>（R-T4-F2）：本类只产出这三个平台侧属性，
 * 不产出任何 span，也不重复框架已产出的 token 属性。
 */
public final class PlatformTraceAttributes {

    private PlatformTraceAttributes() {
    }

    /**
     * 从能力执行上下文产出平台侧链路属性。
     *
     * @param context 能力执行上下文；不可为 {@code null}
     * @param enabledCapabilities 已装配能力标识集合；可为 {@code null}（视为空集合）
     * @return 平台侧链路属性映射（不可修改）
     * @throws IllegalArgumentException 上下文为 {@code null} 时抛出
     */
    public static Map<String, Object> from(
            CapabilityContext context, Collection<String> enabledCapabilities) {
        if (context == null) {
            throw new IllegalArgumentException("能力执行上下文不能为空");
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(TracingAttributes.TENANT_ID, nullToEmpty(context.tenantId()));
        attributes.put(
                TracingAttributes.SPEC_VERSION,
                context.spec() == null || context.spec().metadata() == null
                        ? ""
                        : nullToEmpty(context.spec().metadata().version()));
        attributes.put(
                TracingAttributes.ENABLED_CAPABILITIES,
                enabledCapabilities == null ? java.util.List.of() : java.util.List.copyOf(enabledCapabilities));
        return Map.copyOf(attributes);
    }

    /**
     * 从能力执行上下文产出平台侧链路属性，并附加调用方提供的额外属性。
     *
     * @param context 能力执行上下文；不可为 {@code null}
     * @param enabledCapabilities 已装配能力标识集合；可为 {@code null}（视为空集合）
     * @param extra 额外属性；可为 {@code null}
     * @return 平台侧链路属性映射（不可修改）
     * @throws IllegalArgumentException 上下文为 {@code null} 时抛出
     */
    public static Map<String, Object> from(
            CapabilityContext context,
            Collection<String> enabledCapabilities,
            Map<String, Object> extra) {
        Map<String, Object> attributes =
                new LinkedHashMap<>(from(context, enabledCapabilities));
        if (extra != null) {
            attributes.putAll(extra);
        }
        return Map.copyOf(attributes);
    }

    /**
     * 把 {@code null} 归一化为空串。
     *
     * @param value 原值
     * @return 非空文本
     */
    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
