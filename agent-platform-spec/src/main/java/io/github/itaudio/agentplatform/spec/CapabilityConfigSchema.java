package io.github.itaudio.agentplatform.spec;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 能力配置契约：定义 15 项能力标识各自允许的配置键及其取值约束。
 *
 * <p>取值约束分两类：
 * <ul>
 *   <li>{@link ValueKind#ENUM} —— 取值必须是 {@link ConfigKey#allowedValues()} 中之一；</li>
 *   <li>{@link ValueKind#TYPE} —— 取值的运行时类型必须是 {@link ConfigKey#valueType()} 所述类型。</li>
 * </ul>
 *
 * <p>零框架依赖：仅使用 JDK 类型与 {@link java.util} 集合。
 */
public final class CapabilityConfigSchema {

    /**
     * 权限策略的合法取值集合 —— {@code defaultPolicy} 与 {@code perTool} 共用（R-T4-F4）。
     *
     * <p>两个键共用同一份来源，不可能出现「默认策略与逐工具策略两套词汇」的漂移。
     *
     * <p><b>声明位置</b>：必须在 {@link #SCHEMA} 之前 ——
     * {@code SCHEMA} 的构建要用到它。
     */
    public static final Set<String> PERMISSION_POLICY_VALUES = Set.of("ALLOW", "DENY", "REQUIRE_APPROVAL");

    /**
     * 逐工具策略（{@code permission.perTool}）的合法取值集合（R-T4-F5）。
     *
     * <p><b>为什么单独声明</b>：schema 的类型系统只能表达「这是一个 {@code Map}」，
     * 无法表达「Map 的 value 受某个枚举约束」。因此该键的<b>值域校验责任
     * 落在 spec 校验器</b>上（{@code SpecValidator}）——
     * 本常量是那条校验路径的<b>唯一取值来源</b>，
     * 与 {@code permission.defaultPolicy} 的枚举取值完全一致
     * （{@code ALLOW} / {@code DENY} / {@code REQUIRE_APPROVAL}）。
     *
     * <p>这样，用户按 schema 书写 {@code perTool} 时不会落空，
     * 非法取值也不会被推迟到装配期才暴露。
     */
    public static final Set<String> PER_TOOL_POLICY_VALUES = PERMISSION_POLICY_VALUES;

    /** 能力标识 → 该能力允许的配置键清单。全表唯一来源。 */
    private static final Map<String, List<ConfigKey>> SCHEMA = buildSchema();

    /**
     * 能力标识全表（14 项，契约不得增删改拼写）。
     *
     * <p>本集合直接由 {@link #SCHEMA} 的键派生 —— 二者是同一份数据，不存在两份副本，
     * 因此不可能出现「SCHEMA 增删了能力而全表没同步」的漂移。
     * 校验器判定能力标识可识别性的唯一依据即本集合。
     */
    public static final Set<String> CAPABILITY_IDS = SCHEMA.keySet();

    /** 取值约束类型。 */
    public enum ValueKind {
        /** 取值须为枚举字符串之一。 */
        ENUM,
        /** 取值须为指定运行时类型。 */
        TYPE
    }

    /**
     * 单个能力允许的一个配置键。
     *
     * @param key 配置键名
     * @param kind 取值约束类型
     * @param valueType {@link ValueKind#TYPE} 时的运行时类型全名；{@link ValueKind#ENUM} 时为 null
     * @param allowedValues {@link ValueKind#ENUM} 时的合法取值集合；否则为 null
     */
    public record ConfigKey(
            String key,
            ValueKind kind,
            String valueType,
            Set<String> allowedValues) {

        public static ConfigKey enumKey(String key, String... values) {
            return new ConfigKey(key, ValueKind.ENUM, null, Set.of(values));
        }

        public static ConfigKey typeKey(String key, Class<?> valueType) {
            return new ConfigKey(key, ValueKind.TYPE, valueType.getName(), null);
        }
    }

    private CapabilityConfigSchema() {
    }

    /**
     * 返回指定能力标识允许的配置键清单。
     *
     * @param capabilityId 能力标识
     * @return 允许的配置键；能力标识未知时返回空列表
     */
    public static List<ConfigKey> allowedKeys(String capabilityId) {
        return SCHEMA.getOrDefault(capabilityId, List.of());
    }

    /**
     * 返回本契约覆盖的全部能力标识集合（与 {@link #CAPABILITY_IDS} 同源）。
     *
     * <p>该方法与 {@link #CAPABILITY_IDS} 均派生自 {@link #SCHEMA}，
     * 二者恒等；测试用它做双向包含断言，防止契约表与配置键表漂移。
     *
     * @return 全部能力标识集合
     */
    public static Set<String> capabilityIds() {
        return SCHEMA.keySet();
    }

    /**
     * 判断能力标识是否在契约全表内。
     *
     * @param capabilityId 能力标识
     * @return 是否为契约能力标识
     */
    public static boolean isKnownCapability(String capabilityId) {
        return CAPABILITY_IDS.contains(capabilityId);
    }

    private static Map<String, List<ConfigKey>> buildSchema() {
        return Map.ofEntries(
                Map.entry("memory.shortterm", List.of(
                        ConfigKey.typeKey("maxMessages", Integer.class),
                        ConfigKey.typeKey("maxTokens", Integer.class))),
                Map.entry("memory.working", List.of(
                        ConfigKey.typeKey("maxTasks", Integer.class),
                        ConfigKey.typeKey("maxItemsPerTask", Integer.class),
                        ConfigKey.enumKey("eviction", "LRU", "FIFO"))),
                Map.entry("memory.longterm", List.of(
                        ConfigKey.typeKey("topK", Integer.class),
                        ConfigKey.typeKey("halfLifeHours", Integer.class),
                        ConfigKey.typeKey("minWeight", Double.class),
                        ConfigKey.enumKey("store", "PG_VECTOR", "IN_MEMORY"))),
                Map.entry("memory.episodic", List.of(
                        ConfigKey.typeKey("topK", Integer.class),
                        ConfigKey.typeKey("halfLifeHours", Integer.class),
                        ConfigKey.typeKey("minWeight", Double.class),
                        ConfigKey.enumKey("store", "MEM0", "IN_MEMORY"),
                        // 定期归并的开关与周期（tasks.md 5.3 的「定期」二字）。
                        // 默认关闭 —— 隐式后台任务会在测试与生产里制造不确定性。
                        ConfigKey.typeKey("consolidationEnabled", Boolean.class),
                        ConfigKey.typeKey("consolidationIntervalMinutes", Integer.class))),
                // 心智状态 —— 与情景记忆分属不同层：
                // 情景记忆存「发生过的事」，心智状态存「推断出的判断」。
                Map.entry("memory.mindstate", List.of(
                        // 存储实现标识 —— 取值域就是端口实现标识表里的那一个。
                        // 与长期记忆的「中性槽位」不同，心智状态直接用实现标识，
                        // 因为「部署侧选了哪个实现」与「配置想用哪个实现」
                        // 在这里说的是同一件事。
                        ConfigKey.enumKey("store",
                                PortImplementationIds.MEMORY_MINDSTATE_PGVECTOR,
                                PortImplementationIds.MEMORY_MINDSTATE_IN_MEMORY),
                        // 维度可见性 —— 哪些维度允许进入检索上下文。
                        // 空清单表示「全部维度可见」——
                        // 配了空清单若被读成「什么都不可见」，
                        // 一条空配置就会让整条记忆链路静默失效。
                        ConfigKey.typeKey("visibleDimensions", List.class),
                        ConfigKey.typeKey("topK", Integer.class))),
                Map.entry("rag.generic", List.of(
                        ConfigKey.typeKey("topK", Integer.class),
                        // 注入到提示词的条数上限 —— 与检索上限 topK 是两件事：
                        // topK 决定「检索多少条」，injectLimit 决定「注入多少条」。
                        ConfigKey.typeKey("injectLimit", Integer.class),
                        ConfigKey.typeKey("knowledgeIds", List.class),
                        // <b>语义检索扩展标识</b>（tasks.md 7.8）：
                        // 声明即表示「本智能体的知识检索走语义扩展路径」。
                        // 本期<b>不实现本体语义检索算法</b>，只落地接入契约：
                        // 配置了但扩展未注册/不可用 → 装配期失败并指明不可用（不静默回退）；
                        // 未配置 → 检索行为与通用文档检索完全一致且无额外开销。
                        ConfigKey.typeKey("semanticExtension", String.class),
                        // 内置后端至少两种：http-retrieval（HTTP 形态）与 local-lexical（本地词形）。
                        // 换后端时同一份智能体定义无需修改 —— 后端名只出现在配置里。
                        //
                        // <b>枚举取值必须与真实后端 id 逐字一致</b>（否则装配期 100% 匹配不上）：
                        // 取值来自 {@link KnowledgeProviderIds} —— 标识的唯一来源，
                        // schema / core / adapter 共用它，三处不可能再对不上。
                        // 守护见 ReadmeConsistencyTest#ragProviderEnumValuesMustMatchTheBackendIdContract
                        // 与 RagCapabilityTest#everySchemaProviderValueResolvesToARegisteredBackend。
                        ConfigKey.enumKey(
                                "provider",
                                KnowledgeProviderIds.HTTP_RETRIEVAL,
                                KnowledgeProviderIds.LOCAL_LEXICAL,
                                KnowledgeProviderIds.DEFAULT,
                                KnowledgeProviderIds.IN_MEMORY))),
                // <b>rag.ontology 已登记在契约全表，但本仓库尚无实现</b>。
                //
                // 能力标识全表是**契约**（由 plan 的 Global Constraints 锁定，14 项，
                // 不得增删改拼写）—— 登记的是「哪些能力标识可被声明」，
                // 与「是否已有实现」是**两件事**。
                //
                // 因此这里<b>保留</b>它的配置键，但文档与错误信息必须诚实标注
                // 「尚未实现」：声明了 rag.ontology 却无实现时，装配期由
                // DefaultCapabilityRegistry 抛 CapabilityNotRegisteredException，
                // 消息直指该标识 —— 不是静默忽略，也不是 spec 校验拒标识。
                // 语义检索实现属 tasks.md 7.8 的范围。
                Map.entry("rag.ontology", List.of(
                        ConfigKey.typeKey("topK", Integer.class),
                        ConfigKey.typeKey("knowledgeIds", List.class),
                        ConfigKey.enumKey("provider", "ONTOLOGY", "DEFAULT"))),
                Map.entry("sandbox", List.of(
                        ConfigKey.typeKey("timeoutSeconds", Integer.class),
                        ConfigKey.typeKey("idleTimeoutSeconds", Integer.class),
                        ConfigKey.typeKey("imageWhitelist", List.class),
                        ConfigKey.enumKey("isolation", "PROCESS", "CONTAINER", "MICROVM"),
                        // 资源上限 —— 与执行环境无关，翻译到后端时落到真实参数上。
                        ConfigKey.typeKey("cpuLimit", Double.class),
                        ConfigKey.typeKey("memoryLimitMb", Integer.class),
                        ConfigKey.typeKey("ephemeralStorageMb", Integer.class),
                        // 租约冲突时的行为：WAIT（等待至多 leaseWaitSeconds）或 REJECT（立即返回占用）。
                        // 注意：此处<b>不含任何后端标识</b> —— 后端由部署配置决定（5.12）。
                        ConfigKey.enumKey("leaseWaitPolicy", "WAIT", "REJECT"),
                        ConfigKey.typeKey("leaseWaitSeconds", Integer.class),
                        // 产物投递目标。
                        ConfigKey.typeKey("artifactTargets", List.class))),
                // <b>skills 已实现</b>（Task 5 第 3 批，tasks.md 5.13–5.17）。
                //
                // 键位说明：
                // - maxSkills：可用技能集条数上限（装配期截断）；
                // - source：启用的来源清单（取值来自 SkillCapability.SUPPORTED_SOURCES，
                //   与真实来源标识逐字一致 —— 否则配置写对了也匹配不上来源）；
                // - onSourceFailure：单来源加载失败时的处置策略
                //   （BLOCK 阻断装配 / CONTINUE 以其余来源继续；失败必定被记录）；
                // - enabledSkills / disabledSkills：启用清单与禁用清单
                //   （禁用优先于启用；同一技能同时在两清单 → 装配期报告冲突）；
                // - requireApproval：是否要求人工审批（待审批候选不进入可用技能集）；
                // - scanEnabled：是否启用安全扫描（扫描未通过的候选不晋升）；
                // - unusedThresholdDays：长期未使用的判定阈值（天）。
                Map.entry("skills", List.of(
                        ConfigKey.typeKey("maxSkills", Integer.class),
                        ConfigKey.typeKey("source", List.class),
                        ConfigKey.enumKey("onSourceFailure", "BLOCK", "CONTINUE"),
                        ConfigKey.typeKey("enabledSkills", List.class),
                        ConfigKey.typeKey("disabledSkills", List.class),
                        ConfigKey.typeKey("requireApproval", Boolean.class),
                        ConfigKey.typeKey("scanEnabled", Boolean.class),
                        ConfigKey.typeKey("unusedThresholdDays", Integer.class))),
                // <b>mcp.client 已实现</b>（Task 6，tasks.md 6.1–6.7）。
                //
                // 键位说明：
                // - timeoutMillis：单次工具调用的超时（毫秒）—— 落到真实 HTTP 超时上；
                // - initializationTimeoutMillis：连接初始化握手超时（毫秒）—— 同样落到真实超时；
                // - transport：传输方式（取值来自 McpTransport，三种）；
                // - servers：外部服务器声明清单（对应定义中 type=mcp 的集成声明 id）——
                //   缺省表示「启用全部 mcp 集成声明」，配置后只启用清单内的；
                // - namespace：默认命名空间前缀（装配期落到每个服务器的调用名上）；
                // - disabledTools：被禁用的 MCP 工具清单（按调用名或原始工具名命中）；
                // - perToolPolicy / defaultPolicy：MCP 工具的权限策略
                //   （取值词汇与 permission 能力完全一致：ALLOW / DENY / REQUIRE_APPROVAL）；
                // - rateLimit / rateLimitWindowSeconds：按工具维度的速率限制
                //   （窗口内调用次数上限与窗口时长）；
                // - onServerFailure：非必需服务器连接失败时的处置策略
                //   （BLOCK 阻断装配 / CONTINUE 以其余服务器继续；失败必定被记录）。
                Map.entry("mcp.client", List.of(
                        ConfigKey.typeKey("timeoutMillis", Integer.class),
                        ConfigKey.typeKey("initializationTimeoutMillis", Integer.class),
                        ConfigKey.enumKey("transport", "STREAMABLE_HTTP", "SSE", "STDIO"),
                        ConfigKey.typeKey("servers", List.class),
                        ConfigKey.typeKey("namespace", String.class),
                        ConfigKey.typeKey("disabledTools", List.class),
                        ConfigKey.typeKey("perToolPolicy", Map.class),
                        ConfigKey.enumKey("defaultPolicy", PERMISSION_POLICY_VALUES.toArray(new String[0])),
                        ConfigKey.typeKey("rateLimit", Integer.class),
                        ConfigKey.typeKey("rateLimitWindowSeconds", Integer.class),
                        ConfigKey.enumKey("onServerFailure", "BLOCK", "CONTINUE"))),
                // <b>mcp.server 已实现</b>（Task 6，tasks.md 6.8）。
                //
                // <b>本期范围</b>：tasks.md 6.8 明确「本期仅保留声明识别与
                // 工具参数定义校验能力」—— 因此本能力做声明识别与参数定义校验，
                // <b>不提供任何服务端端点</b>。
                // <b>推迟至后续变更（P3）</b>：完整的 MCP 服务端
                // （协议握手、工具托管与对外发布）属 P3，本期不实现。
                Map.entry("mcp.server", List.of(
                        ConfigKey.typeKey("timeoutMillis", Integer.class),
                        ConfigKey.typeKey("initializationTimeoutMillis", Integer.class),
                        ConfigKey.enumKey("transport", "STREAMABLE_HTTP", "SSE", "STDIO"),
                        ConfigKey.enumKey("namespace", "DEFAULT"),
                        ConfigKey.typeKey("exposedTools", List.class))),
                Map.entry("tracing", List.of(
                        // 「追踪启停开关」：0 关闭、非 0 开启。
                        // 框架的追踪中间件只有无参构造器，平台无法传递真正的采样率，
                        // 故此处不提供 sampleRatio 键 —— 该键名不副实（Minor-3）。
                        ConfigKey.typeKey("enabled", Double.class),
                        ConfigKey.enumKey("exporter", "OTLP", "CONSOLE", "NONE"))),
                Map.entry("multiagent", List.of(
                        ConfigKey.typeKey("maxDepth", Integer.class),
                        ConfigKey.typeKey("maxAgents", Integer.class),
                        ConfigKey.enumKey("strategy", "SEQUENTIAL", "PARALLEL", "HIERARCHICAL"))),
                Map.entry("permission", List.of(
                        // 默认策略与逐工具策略共用同一取值集合（R-T4-F4）——
                        // 两套词汇会让用户按 schema 写的配置在平台侧落空。
                        ConfigKey.enumKey(
                                "defaultPolicy",
                                PERMISSION_POLICY_VALUES.toArray(new String[0])),
                        // <b>此处不提供 timeoutSeconds 键</b>：
                        // 框架权限包（io.agentscope.core.permission.*：PermissionEngine /
                        // PermissionContextState / PermissionDecision / PermissionRule /
                        // PermissionMode）<b>完全没有 timeout / Duration 概念</b>；
                        // spec 侧的权限要求也只有「始终允许 / 始终询问 / 拒绝」三态，
                        // 没有任何超时要求。SPI 权限契约里也没有超时参数。
                        //
                        // 硬接线只能引入一层平台无法真正兑现的语义 ——
                        // 框架不提供审批等待的超时钩子，平台设了也兑现不了。
                        // 与 tracing.sampleRatio 同理：键名不副实的键不提供，
                        // 而不是「登记了却从不生效」。
                        //
                        // 逐工具策略：工具名 → 策略（ALLOW / DENY / REQUIRE_APPROVAL）
                        //
                        // 值域校验前移到 spec 校验器（R-T4-F5）：schema 的类型系统
                        // 只能表达「这是一个 Map」，无法表达「Map 的 value 受某个枚举约束」。
                        // 故该键的<b>值域由 {@code SpecValidator} 负责</b> ——
                        // 见 {@link #PER_TOOL_POLICY_VALUES}。任何绕过 spec 校验器
                        // 直接构造配置的调用方，错误会在装配期被暴露。
                        ConfigKey.typeKey("perTool", Map.class),
                        // 已声明的工具名清单：用于装配期校验逐工具策略引用的工具是否已知
                        ConfigKey.typeKey("knownTools", List.class))),
                Map.entry("toolsearch", List.of(
                        ConfigKey.typeKey("limit", Integer.class),
                        ConfigKey.typeKey("topK", Integer.class))));
    }
}
