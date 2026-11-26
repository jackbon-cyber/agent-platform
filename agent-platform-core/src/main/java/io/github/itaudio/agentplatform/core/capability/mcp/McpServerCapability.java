package io.github.itaudio.agentplatform.core.capability.mcp;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.mcp.McpServerToolDefinition;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP 服务端扩展接入点（{@code mcp.server}）—— 声明识别与工具参数定义校验。
 *
 * <p><b>本期范围（P0 / P1）</b>：tasks.md 6.8 明确
 * 「实现平台作为 MCP 服务端的扩展接入点（<b>本期仅保留声明识别与工具参数定义校验能力</b>），
 * 验证未声明时不提供服务端端点且无额外开销、声明后可校验非法参数定义并给出可定位错误」。
 * 因此本能力做两件事：
 * <ol>
 *   <li><b>声明识别</b> —— 识别平台作为 MCP 服务端的扩展能力已被声明；</li>
 *   <li><b>工具参数定义校验</b> —— 校验对外暴露的工具参数定义是否合法，
 *       非法即拒绝注册并给出<b>可定位</b>的错误。</li>
 * </ol>
 *
 * <p><b>推迟至后续变更（P3）</b>：<b>完整的 MCP 服务端</b>（真正的服务端端点、
 * 协议握手、工具托管与对外发布）属 P3，<b>本期不实现</b>。
 * 本能力<b>不提供任何服务端端点</b>，也<b>不产生任何运行期开销</b> ——
 * 全部工作止于装配期的声明识别与参数定义校验。
 * 框架侧亦无 MCP 服务端实现（AgentScope Java 2.0.4 只提供 MCP 客户端，
 * 见 adapter 的 COMPATIBILITY.md §3）。
 *
 * <p><b>「尚未实现」必须可见</b>（不可静默成功）：
 * 用户配置了 {@code exposedTools}（那是在要求平台真的提供 MCP 服务端）时，
 * {@link #apply} 抛 {@link McpServerNotImplementedException}，
 * 消息指明「服务端端点本期尚未实现（P3 推迟至后续变更）」。
 * 「装配成功却什么都没发生」比明确报错更糟 ——
 * 用户会以为工具已经可被外部 MCP 客户端调用。
 *
 * <p><b>尚未生效的键被显式拒绝</b>：{@link #PENDING_CONFIG_KEYS} 中的键
 * （两个超时与传输方式）在 schema 中已登记（契约锁定，不得增删），
 * 但本期没有可生效的对象 —— 装配期配了就<b>明确报错</b>，
 * 绝不接受「配了却没反应」。
 *
 * <p><b>未声明即无行为</b>：能力实现可能已注册但当前定义未声明它，
 * 此时所有入口抛 {@link IllegalStateException} —— 「未声明时不提供服务端端点且无额外开销」。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 */
public final class McpServerCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "mcp.server";

    /** 配置键：单次工具调用超时（毫秒）。 */
    public static final String CONFIG_TIMEOUT_MILLIS = "timeoutMillis";

    /** 配置键：连接初始化握手超时（毫秒）。 */
    public static final String CONFIG_INITIALIZATION_TIMEOUT_MILLIS = "initializationTimeoutMillis";

    /** 配置键：传输方式。 */
    public static final String CONFIG_TRANSPORT = "transport";

    /** 配置键：命名空间。 */
    public static final String CONFIG_NAMESPACE = "namespace";

    /** 配置键：对外暴露的工具清单（工具名 → 参数定义）。 */
    public static final String CONFIG_EXPOSED_TOOLS = "exposedTools";

    /** 命名空间取值：默认命名空间。 */
    public static final String NAMESPACE_DEFAULT = "DEFAULT";

    /**
     * 本能力<b>真正生效</b>的配置键集合。
     *
     * <p><b>为什么不是 schema 中 {@code mcp.server} 的全部键</b>：
     * 本期的服务端端点属 P3 未实现 ——
     * {@link #CONFIG_TIMEOUT_MILLIS}、{@link #CONFIG_INITIALIZATION_TIMEOUT_MILLIS}
     * 与 {@link #CONFIG_TRANSPORT} 在当前<b>没有任何可生效的对象</b>
     * （没有服务端端点，就没有被服务端执行的那个超时）。
     * 「校验通过」<b>不等于</b>「生效」——
     * 把它们登记进生效集合，就是 R-T5-5 禁止的「登记了却从不生效」。
     *
     * <p>因此这三个键走「登记 ≠ 已实现」通道：
     * 见 {@link #PENDING_CONFIG_KEYS} 与
     * {@link io.github.itaudio.agentplatform.core.capability.ConfigKeyEffectivenessGuardTest}
     * 对「待生效键」的守护。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_NAMESPACE,
            CONFIG_EXPOSED_TOOLS);

    /**
     * 本能力<b>尚未生效</b>的配置键集合 —— 已在 schema 中登记，但因 P3 推迟而无生效对象。
     *
     * <p><b>为什么单列一份而不是直接不登记</b>：
     * 能力标识全表与 schema 键表是<b>契约</b>（锁定 14 项、键名逐字固定），
     * 不得增删改拼写。契约登记了键，实现侧就必须诚实说明它<b>尚未</b>生效 ——
     * 而不是把它悄悄算进生效集合。
     *
     * <p>这些键在装配期会被<b>明确拒绝</b>（见 {@link #apply}），
     * 用户不会得到「配了却没反应」的静默体验。
     */
    public static final Set<String> PENDING_CONFIG_KEYS = Set.of(
            CONFIG_TIMEOUT_MILLIS,
            CONFIG_INITIALIZATION_TIMEOUT_MILLIS,
            CONFIG_TRANSPORT);

    /** 参数定义中承载参数属性的键名。 */
    public static final String PARAMETERS_SCHEMA_KEY = "parameters";

    /** 参数定义中合法的 schema 类型。 */
    public static final Set<String> ALLOWED_SCHEMA_TYPES =
            Set.of("object", "string", "number", "integer", "boolean", "array");

    /** 本次装配是否声明并装配了本能力。 */
    private volatile boolean assembled;

    /** 本次装配生效的命名空间。 */
    private volatile String namespace = NAMESPACE_DEFAULT;

    /** 本次装配生效的对外暴露工具清单。 */
    private volatile List<McpServerToolDefinition> exposedTools = List.of();

    /**
     * 构造 MCP 服务端扩展接入点能力。
     */
    public McpServerCapability() {
    }

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void onAssemblyStart() {
        this.assembled = false;
        this.namespace = NAMESPACE_DEFAULT;
        this.exposedTools = List.of();
    }

    @Override
    public void validate(CapabilityContext context) {
        // 尚未生效的键：装配期明确拒绝 —— 绝不接受「配了却没反应」。
        rejectPendingConfigKeys(context);

        String transportValue = CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_TRANSPORT, "");
        if (!transportValue.isEmpty()) {
            McpTransport.parse(transportValue);
        }
        String namespaceValue = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_NAMESPACE, NAMESPACE_DEFAULT);
        if (!NAMESPACE_DEFAULT.equals(namespaceValue)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_NAMESPACE + " 取值非法: "
                            + namespaceValue + "，合法取值: " + NAMESPACE_DEFAULT);
        }
        // 工具参数定义校验 —— 非法即拒绝注册并给出可定位的错误。
        readExposedTools(context);
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        rejectPendingConfigKeys(context);

        // 声明识别：即便不配置 exposedTools，声明 mcp.server 也会被识别。
        this.namespace = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_NAMESPACE, NAMESPACE_DEFAULT);
        this.exposedTools = readExposedTools(context);

        if (!this.exposedTools.isEmpty()) {
            // 用户配置了对外暴露的工具 —— 那是在要求平台**真的**提供 MCP 服务端。
            // 本期该能力（P3）尚未实现，不能「装配成功却什么都没发生」——
            // 那比明确报错更糟。给出可定位的错误，说清「尚未实现」与「推迟至何处」。
            throw new McpServerNotImplementedException(
                    "能力 " + CAPABILITY_ID + " 的服务端端点本期尚未实现"
                            + "（P3 推迟至后续变更）：当前仅支持工具参数定义校验，"
                            + "未注册任何服务端端点。"
                            + "已识别到 " + this.exposedTools.size() + " 个对外暴露的工具定义，"
                            + "但它们无法被发布为 MCP 工具。");
        }

        this.assembled = true;
    }

    /**
     * 拒绝配置了「尚未生效」的键。
     *
     * <p><b>为什么必须显式拒绝</b>：这些键在 schema 中已登记（契约锁定，不得增删），
     * 但本期没有可生效的对象。若静默接受，用户会得到
     * 「配了超时，服务端端点根本没起」的静默体验 ——
     * 那正是 R-T5-5 要防的「登记了却从不生效」的另一种形态。
     * 明确报错让「尚未实现」这件事在装配期就<b>可见</b>。
     *
     * @param context 能力执行上下文
     * @throws IllegalArgumentException 配置了尚未生效的键时抛出
     */
    private void rejectPendingConfigKeys(CapabilityContext context) {
        Map<String, Object> config = CapabilityConfigs.of(context, CAPABILITY_ID);
        for (String pendingKey : PENDING_CONFIG_KEYS) {
            if (!config.containsKey(pendingKey) || config.get(pendingKey) == null) {
                continue;
            }
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + pendingKey + " 尚未实现"
                            + "（服务端端点属 P3，推迟至后续变更）："
                            + "当前没有服务端端点可施加该超时，该键当前无生效对象，拒绝接受");
        }
    }

    /**
     * 返回该扩展能力是否已被声明并装配。
     *
     * <p><b>声明识别的入口</b>：spec 要求
     * 「平台识别该扩展能力已被声明」。
     *
     * @return 已声明返回 {@code true}
     */
    public boolean declared() {
        return assembled;
    }

    /**
     * 返回本次装配生效的对外暴露工具清单。
     *
     * @return 工具定义列表；未装配时返回空列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<McpServerToolDefinition> exposedTools() {
        requireAssembled();
        return List.copyOf(exposedTools);
    }

    /**
     * 返回本次装配生效的命名空间。
     *
     * @return 命名空间；未装配时返回 {@link #NAMESPACE_DEFAULT}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public String namespace() {
        requireAssembled();
        return namespace;
    }

    /**
     * 读取并校验对外暴露的工具清单。
     *
     * @param context 能力执行上下文
     * @return 工具定义列表；未配置时返回空列表
     * @throws IllegalArgumentException 参数定义非法时抛出，消息指明工具名与问题
     */
    private List<McpServerToolDefinition> readExposedTools(CapabilityContext context) {
        Object raw = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_EXPOSED_TOOLS);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> rawList)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EXPOSED_TOOLS + " 必须为工具定义列表");
        }
        List<McpServerToolDefinition> definitions = new ArrayList<>(rawList.size());
        for (Object entry : rawList) {
            definitions.add(parseToolDefinition(entry));
        }
        return List.copyOf(definitions);
    }

    /**
     * 解析并校验一个工具定义。
     *
     * @param entry 配置中的工具定义项
     * @return 工具定义
     * @throws IllegalArgumentException 定义非法时抛出，消息指明工具名与问题
     */
    private McpServerToolDefinition parseToolDefinition(Object entry) {
        if (!(entry instanceof Map<?, ?> toolMap)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EXPOSED_TOOLS
                            + " 中的工具定义必须是映射");
        }
        Object rawName = toolMap.get("name");
        String toolName = rawName == null ? "" : String.valueOf(rawName).trim();
        if (toolName.isEmpty()) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EXPOSED_TOOLS + " 中存在缺少工具名的定义");
        }
        Object rawParameters = toolMap.get(PARAMETERS_SCHEMA_KEY);
        if (rawParameters == null) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的工具 " + toolName + " 缺少参数定义（"
                            + PARAMETERS_SCHEMA_KEY + "），注册被拒绝");
        }
        if (!(rawParameters instanceof Map<?, ?> parametersMap)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的工具 " + toolName + " 的参数定义格式非法："
                            + PARAMETERS_SCHEMA_KEY + " 必须是映射，实际类型: "
                            + rawParameters.getClass().getSimpleName());
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        parametersMap.forEach((key, value) -> parameters.put(String.valueOf(key), value));

        Object schemaType = parameters.get(McpServerToolDefinition.TYPE_SCHEMA_KEY);
        if (schemaType == null) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的工具 " + toolName + " 的参数定义格式非法：缺少 type");
        }
        String typeName = String.valueOf(schemaType).trim();
        if (!ALLOWED_SCHEMA_TYPES.contains(typeName)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的工具 " + toolName + " 的参数定义格式非法：type 取值 "
                            + typeName + " 不在合法集合内，合法取值: " + ALLOWED_SCHEMA_TYPES);
        }
        Object properties = parameters.get(McpServerToolDefinition.PROPERTIES_SCHEMA_KEY);
        if ("object".equals(typeName)) {
            if (properties == null) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的工具 " + toolName
                                + " 的参数定义格式非法：type 为 object 时必须声明 "
                                + McpServerToolDefinition.PROPERTIES_SCHEMA_KEY);
            }
            if (!(properties instanceof Map<?, ?>)) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的工具 " + toolName
                                + " 的参数定义格式非法："
                                + McpServerToolDefinition.PROPERTIES_SCHEMA_KEY + " 必须是映射");
            }
        }
        Object rawDescription = toolMap.get("description");
        return new McpServerToolDefinition(
                toolName,
                rawDescription == null ? "" : String.valueOf(rawDescription),
                parameters);
    }

    /**
     * 断言本能力已被装配。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，"
                            + "平台不提供 MCP 服务端端点且无额外开销");
        }
    }
}
