package io.github.itaudio.agentplatform.spec;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 端口实现标识的<b>唯一来源</b> —— 38 个端口实现标识的收敛常量表。
 *
 * <p><b>为什么标识要放在 spec 层</b>：端口实现标识同时出现在四处：
 * <ol>
 *   <li>能力配置的取值约束（{@code CapabilityConfigSchema} 的枚举）；</li>
 *   <li>端口实现的 {@code IMPLEMENTATION_ID}（adapter 层）；</li>
 *   <li>端口实现清单（core 层 {@code PortImplementationCatalog}）；</li>
 *   <li>部署侧配置 {@code agent-platform.ports.*} 与 {@code agent.yaml} 的端口选择。</li>
 * </ol>
 * 若各写一份字面量，就会出现「配置写的是 {@code knowledge.retriever.chroma}，
 * 注册的是 {@code chroma}」这类<b>必然匹配不上</b>的漂移 ——
 * 装配期 100% 失败，而错误信息还会指向「实现不可用」，把人引向错误方向。
 *
 * <p><b>为什么不是 spi 层</b>：模块依赖方向是 {@code spec ← spi ← core}，
 * spi 依赖 spec —— 因此放在 spec 才能被 spi / core / adapter 共同引用，
 * 且 {@code CapabilityConfigSchema}（同在 spec 层）无需反向依赖。
 *
 * <p><b>标识形态约定</b>：{@code <端口标识>.<实现后缀>}，
 * 例如端口 {@code knowledge.retriever} 的实现 {@code knowledge.retriever.chroma}。
 * 端口标识本身由各 SPI 契约的 {@code PORT_ID} 定义，本类只声明实现侧。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class PortImplementationIds {

    // ---- 模型供给端口（model.provider）------------------------------------------------

    /** 模型供给 —— HTTP 形态。 */
    public static final String MODEL_PROVIDER_HTTP = "model.provider.http";

    /** 模型供给 —— 固定应答（降级实现）。 */
    public static final String MODEL_PROVIDER_FIXED = "model.provider.fixed";

    // ---- 消息总线端口（message.bus）--------------------------------------------------

    /** 消息总线 —— Kafka。 */
    public static final String MESSAGE_BUS_KAFKA = "message.bus.kafka";

    /** 消息总线 —— RocketMQ。 */
    public static final String MESSAGE_BUS_ROCKETMQ = "message.bus.rocketmq";

    /** 消息总线 —— 本地文件。 */
    public static final String MESSAGE_BUS_FILE = "message.bus.file";

    /** 消息总线 —— 内存态（降级实现）。 */
    public static final String MESSAGE_BUS_IN_MEMORY = "message.bus.in-memory";

    // ---- 知识检索端口（knowledge.retriever）--------------------------------------------

    /** 知识检索 —— pgvector。 */
    public static final String KNOWLEDGE_RETRIEVER_PGVECTOR = "knowledge.retriever.pgvector";

    /** 知识检索 —— Chroma。 */
    public static final String KNOWLEDGE_RETRIEVER_CHROMA = "knowledge.retriever.chroma";

    /** 知识检索 —— HTTP 外部检索服务。 */
    public static final String KNOWLEDGE_RETRIEVER_HTTP = "knowledge.retriever.http";

    /** 知识检索 —— 本地词形匹配（降级实现）。 */
    public static final String KNOWLEDGE_RETRIEVER_LOCAL_LEXICAL = "knowledge.retriever.local-lexical";

    /** 知识检索 —— 内存态（降级实现）。 */
    public static final String KNOWLEDGE_RETRIEVER_IN_MEMORY = "knowledge.retriever.in-memory";

    // ---- 知识索引端口（knowledge.indexer）------------------------------------------------

    /** 知识索引 —— pgvector。 */
    public static final String KNOWLEDGE_INDEXER_PGVECTOR = "knowledge.indexer.pgvector";

    /** 知识索引 —— 内存态（降级实现）。 */
    public static final String KNOWLEDGE_INDEXER_IN_MEMORY = "knowledge.indexer.in-memory";

    // ---- 语义记忆端口（memory.semantic）------------------------------------------------

    /** 语义记忆 —— pgvector。 */
    public static final String MEMORY_SEMANTIC_PGVECTOR = "memory.semantic.pgvector";

    /** 语义记忆 —— mem0。 */
    public static final String MEMORY_SEMANTIC_MEM0 = "memory.semantic.mem0";

    /** 语义记忆 —— 内存态（降级实现）。 */
    public static final String MEMORY_SEMANTIC_IN_MEMORY = "memory.semantic.in-memory";

    // ---- 心智状态端口（memory.mindstate）------------------------------------------------

    /** 心智状态 —— pgvector。 */
    public static final String MEMORY_MINDSTATE_PGVECTOR = "memory.mindstate.pgvector";

    /** 心智状态 —— 内存态（降级实现）。 */
    public static final String MEMORY_MINDSTATE_IN_MEMORY = "memory.mindstate.in-memory";

    // ---- 溯源端口（memory.provenance）--------------------------------------------------

    /** 溯源 —— pgvector。 */
    public static final String MEMORY_PROVENANCE_PGVECTOR = "memory.provenance.pgvector";

    /** 溯源 —— 内存态（降级实现）。 */
    public static final String MEMORY_PROVENANCE_IN_MEMORY = "memory.provenance.in-memory";

    // ---- 意图推理端口（memory.intent）--------------------------------------------------

    /** 意图推理 —— 模型推理。 */
    public static final String MEMORY_INTENT_LLM = "memory.intent.llm";

    /** 意图推理 —— 规则兜底（降级实现）。 */
    public static final String MEMORY_INTENT_FALLBACK = "memory.intent.fallback";

    // ---- 配置来源端口（config.source）--------------------------------------------------

    /** 配置来源 —— HTTP。 */
    public static final String CONFIG_SOURCE_HTTP = "config.source.http";

    /** 配置来源 —— 本地文件（降级实现）。 */
    public static final String CONFIG_SOURCE_FILE = "config.source.file";

    // ---- 配置注册表端口（config.registry）----------------------------------------------

    /** 配置注册表 —— HTTP。 */
    public static final String CONFIG_REGISTRY_HTTP = "config.registry.http";

    /** 配置注册表 —— 本地（降级实现）。 */
    public static final String CONFIG_REGISTRY_LOCAL = "config.registry.local";

    // ---- MCP 注册中心端口（config.mcp-registry）----------------------------------------

    /** MCP 注册中心 —— HTTP（Nacos MCP Registry OpenAPI，生产实现）。 */
    public static final String CONFIG_MCP_REGISTRY_HTTP = "config.mcp-registry.http";

    /** MCP 注册中心 —— 本地（降级实现）。 */
    public static final String CONFIG_MCP_REGISTRY_LOCAL = "config.mcp-registry.local";

    // ---- 审计出口端口（audit.sink）------------------------------------------------------

    /** 审计出口 —— 文件。 */
    public static final String AUDIT_SINK_FILE = "audit.sink.file";

    /** 审计出口 —— 本地（降级实现）。 */
    public static final String AUDIT_SINK_LOCAL = "audit.sink.local";

    // ---- 评测数据集端口（eval.dataset）-------------------------------------------------

    /** 评测数据集 —— 文件。 */
    public static final String EVAL_DATASET_FILE = "eval.dataset.file";

    /** 评测数据集 —— 本地（降级实现）。 */
    public static final String EVAL_DATASET_LOCAL = "eval.dataset.local";

    // ---- 评测裁判端口（eval.judge）-----------------------------------------------------

    /** 评测裁判 —— HTTP。 */
    public static final String EVAL_JUDGE_HTTP = "eval.judge.http";

    /** 评测裁判 —— 规则（降级实现）。 */
    public static final String EVAL_JUDGE_RULE = "eval.judge.rule";

    // ---- 指标来源端口（metrics.source）-------------------------------------------------

    /** 指标来源 —— Prometheus。 */
    public static final String METRICS_SOURCE_PROMETHEUS = "metrics.source.prometheus";

    /** 指标来源 —— 本地（降级实现）。 */
    public static final String METRICS_SOURCE_LOCAL = "metrics.source.local";

    // ---- 威胁扫描端口（security.threat）------------------------------------------------

    /** 威胁扫描 —— HTTP。 */
    public static final String SECURITY_THREAT_HTTP = "security.threat.http";

    /** 威胁扫描 —— 本地规则（降级实现）。 */
    public static final String SECURITY_THREAT_LOCAL = "security.threat.local";

    // ---- 意图解析端口（intent.resolver）------------------------------------------------

    /** 意图解析 —— 规则表。 */
    /** 意图解析 —— 规则表（生产）。 */
    public static final String INTENT_RESOLVER_RULE = "intent.resolver.rule";

    // ---- 执行单元端口（execution.unit）-----------------------------------------------

    /** 执行单元 —— PostgreSQL 持久化（生产）。 */
    public static final String EXECUTION_UNIT_POSTGRES = "execution.unit.postgres";

    /** 执行单元 —— 内存态（降级实现，不跨进程存活）。 */
    public static final String EXECUTION_UNIT_IN_MEMORY = "execution.unit.in-memory";

    /** 意图解析 —— 兜底（降级实现）。 */
    public static final String INTENT_RESOLVER_FALLBACK = "intent.resolver.fallback";

    // ---- MCP 工具调用端口（orchestration.mcp）-------------------------------------------

    /** MCP 工具调用 —— 真实调用。 */
    public static final String ORCHESTRATION_MCP_INVOKER = "orchestration.mcp.invoker";

    /** MCP 工具调用 —— 兜底（降级实现）。 */
    public static final String ORCHESTRATION_MCP_FALLBACK = "orchestration.mcp.fallback";

    // ---- 技能执行端口（orchestration.skill）----------------------------------------------

    /** 技能执行 —— 内存态。 */
    public static final String ORCHESTRATION_SKILL_IN_MEMORY = "orchestration.skill.in-memory";

    /** 技能执行 —— 兜底（降级实现）。 */
    public static final String ORCHESTRATION_SKILL_FALLBACK = "orchestration.skill.fallback";

    // ---- 子智能体执行端口（orchestration.subagent）---------------------------------------

    /** 子智能体执行 —— 进程内。 */
    public static final String ORCHESTRATION_SUBAGENT_IN_PROCESS = "orchestration.subagent.in-process";

    /** 子智能体执行 —— 兜底（降级实现）。 */
    public static final String ORCHESTRATION_SUBAGENT_FALLBACK = "orchestration.subagent.fallback";

    /**
     * 端口标识 → 该端口下全部实现标识的映射。
     *
     * <p><b>为什么在这里维护一份</b>：能力配置需要按端口查询「本端口有哪些实现可选」，
     * 而实现标识的<b>归属端口</b>是本表的另一半信息 ——
     * 实现类自己知道「我实现哪个端口」，但配置侧需要按端口反查。
     *
     * <p>本表与 {@code PortImplementationCatalog}（core 层）的清单必须<b>逐字一致</b> ——
     * 守护测试 {@code PortImplementationIdsConsistencyTest} 断言两者相等。
     */
    private static final Map<String, Set<String>> BY_PORT = buildByPort();

    /**
     * 返回全部端口实现标识。
     *
     * @return 实现标识集合
     */
    public static Set<String> all() {
        return BY_PORT.values().stream()
                .flatMap(Set::stream)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * 返回指定端口下的全部实现标识。
     *
     * @param portId 端口标识
     * @return 实现标识集合；端口未知时返回空集合
     */
    public static Set<String> ofPort(String portId) {
        if (portId == null || portId.isBlank()) {
            return Set.of();
        }
        return BY_PORT.getOrDefault(portId.trim(), Set.of());
    }

    /**
     * 返回「端口标识 → 该端口下全部实现标识」的完整映射。
     *
     * <p><b>为什么需要这个出口</b>：
     * 守护测试要核对「SPI 里定义的每个端口都在本表登记」——
     * 而 {@link #ofPort(String)} 只能回答「某个端口下有哪些实现」，
     * 回答不了「本表登记了哪些端口」。
     * 没有这个出口，守护测试就只能维护一份<b>手写副本</b> ——
     * 而手写副本正是漂移的来源。
     *
     * @return 端口标识 → 实现标识集合的映射
     */
    public static Map<String, Set<String>> byPort() {
        return BY_PORT;
    }

    /**
     * 判断给定标识是否为已登记的端口实现标识。
     *
     * @param implementationId 实现标识
     * @return 已登记时为 {@code true}
     */
    public static boolean isKnown(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            return false;
        }
        return all().contains(implementationId.trim());
    }

    /**
     * 构造「端口标识 → 实现标识集合」的映射。
     *
     * @return 映射
     */
    private static Map<String, Set<String>> buildByPort() {
        Map<String, Set<String>> byPort = new LinkedHashMap<>();
        byPort.put("model.provider", Set.of(MODEL_PROVIDER_HTTP, MODEL_PROVIDER_FIXED));
        byPort.put("message.bus", Set.of(
                MESSAGE_BUS_KAFKA, MESSAGE_BUS_ROCKETMQ, MESSAGE_BUS_FILE, MESSAGE_BUS_IN_MEMORY));
        byPort.put("knowledge.retriever", Set.of(
                KNOWLEDGE_RETRIEVER_PGVECTOR,
                KNOWLEDGE_RETRIEVER_CHROMA,
                KNOWLEDGE_RETRIEVER_HTTP,
                KNOWLEDGE_RETRIEVER_LOCAL_LEXICAL,
                KNOWLEDGE_RETRIEVER_IN_MEMORY));
        byPort.put("knowledge.indexer", Set.of(
                KNOWLEDGE_INDEXER_PGVECTOR,
                KNOWLEDGE_INDEXER_IN_MEMORY));
        byPort.put("memory.semantic", Set.of(
                MEMORY_SEMANTIC_PGVECTOR, MEMORY_SEMANTIC_MEM0, MEMORY_SEMANTIC_IN_MEMORY));
        byPort.put("memory.mindstate", Set.of(
                MEMORY_MINDSTATE_PGVECTOR, MEMORY_MINDSTATE_IN_MEMORY));
        byPort.put("memory.provenance", Set.of(
                MEMORY_PROVENANCE_PGVECTOR, MEMORY_PROVENANCE_IN_MEMORY));
        byPort.put("memory.intent", Set.of(
                MEMORY_INTENT_LLM, MEMORY_INTENT_FALLBACK));
        byPort.put("config.source", Set.of(CONFIG_SOURCE_HTTP, CONFIG_SOURCE_FILE));
        byPort.put("config.registry", Set.of(CONFIG_REGISTRY_HTTP, CONFIG_REGISTRY_LOCAL));
        byPort.put("config.mcp-registry", Set.of(CONFIG_MCP_REGISTRY_HTTP, CONFIG_MCP_REGISTRY_LOCAL));
        byPort.put("audit.sink", Set.of(AUDIT_SINK_FILE, AUDIT_SINK_LOCAL));
        byPort.put("eval.dataset", Set.of(EVAL_DATASET_FILE, EVAL_DATASET_LOCAL));
        byPort.put("eval.judge", Set.of(EVAL_JUDGE_HTTP, EVAL_JUDGE_RULE));
        byPort.put("metrics.source", Set.of(METRICS_SOURCE_PROMETHEUS, METRICS_SOURCE_LOCAL));
        byPort.put("security.threat", Set.of(SECURITY_THREAT_HTTP, SECURITY_THREAT_LOCAL));
        byPort.put("intent.resolver", Set.of(INTENT_RESOLVER_RULE, INTENT_RESOLVER_FALLBACK));
        byPort.put("execution.unit", Set.of(EXECUTION_UNIT_POSTGRES, EXECUTION_UNIT_IN_MEMORY));
        byPort.put("orchestration.mcp", Set.of(ORCHESTRATION_MCP_INVOKER, ORCHESTRATION_MCP_FALLBACK));
        byPort.put("orchestration.skill", Set.of(
                ORCHESTRATION_SKILL_IN_MEMORY, ORCHESTRATION_SKILL_FALLBACK));
        byPort.put("orchestration.subagent", Set.of(
                ORCHESTRATION_SUBAGENT_IN_PROCESS, ORCHESTRATION_SUBAGENT_FALLBACK));
        return Map.copyOf(byPort);
    }

    private PortImplementationIds() {
    }
}
