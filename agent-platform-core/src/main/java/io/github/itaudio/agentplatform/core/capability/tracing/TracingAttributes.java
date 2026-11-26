package io.github.itaudio.agentplatform.core.capability.tracing;

/**
 * 平台侧链路属性名。
 *
 * <p><b>为什么只有三个</b>（R-T4-2）：框架的 OTel 中间件已经产出
 * 三层 span（智能体调用 / 模型调用 / 工具执行）与 GenAI 语义约定的
 * token 属性（{@code gen_ai.usage.input_tokens} 等）。
 * 平台<b>不重复实现</b>这些属性，只补齐框架无从得知、
 * 且只有平台掌握的三个平台侧属性：
 *
 * <ul>
 *   <li>{@code agent.tenant_id} —— 租户标识（框架层不存在租户概念）；</li>
 *   <li>{@code agent.spec_version} —— 智能体定义版本；</li>
 *   <li>{@code agent.capabilities} —— 本次运行实际生效的能力集合。</li>
 * </ul>
 *
 * <p>属性名采用 {@code agent.*} 命名空间，与 GenAI 语义约定
 * （{@code gen_ai.*}）区分，避免两者混淆。
 */
public final class TracingAttributes {

    /** 租户标识。 */
    public static final String TENANT_ID = "agent.tenant_id";

    /** 智能体定义版本。 */
    public static final String SPEC_VERSION = "agent.spec_version";

    /** 本次运行实际生效的能力集合。 */
    public static final String ENABLED_CAPABILITIES = "agent.capabilities";

    private TracingAttributes() {
    }
}
