package io.github.itaudio.agentplatform.core.capability.knowledge;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import io.github.itaudio.agentplatform.spi.knowledge.SemanticRetrievalExtension;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.KnowledgeProviderIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 通用知识检索能力（{@code rag.generic}）—— 按知识库标识检索并注入提示词。
 *
 * <p><b>能力自身是入口，不是转发器</b>（Task 4 的教训）：
 * 调用方经本能力的 {@link #ingest(String, KnowledgeDocument)} /
 * {@link #retrieve(String, String)} / {@link #inject(String, String)} 操作知识，
 * 不绕到 {@link KnowledgeProvider} 实现去测。
 *
 * <p><b>注入位置固定（RAG 优先级）</b>：检索结果注入
 * {@link PromptPriority#RAG}（序号 600），
 * SHALL NOT 注入到其他位置 —— 该位置之后的其他提示词内容顺序不变。
 *
 * <p><b>注入数量受声明上限约束</b>：注入条数取
 * 「检索命中条数」与「能力配置声明的注入上限（{@code injectLimit}）」中的较小者。
 *
 * <p><b>检索失败降级（R-T5-3 同源原则）</b>：知识库不可用或检索失败时，
 * 本能力<b>捕获</b>异常、记入 {@code CapabilityAudit}，
 * 并降级为「无检索结果」<b>继续运行</b> ——
 * SHALL NOT 使整个运行失败。
 *
 * <p><b>后端不可用时装配期失败</b>：装配期解析出生效后端后检查其可用性，
 * 不可用即抛异常并指明后端不可用，SHALL NOT 静默回退到其它后端。
 * <b>被检查的是「按配置解析出的那个后端」</b>，不是构造注入的默认后端 ——
 * 否则「默认后端不可用、配置切到别的可用后端」这种降级场景会被误杀。
 *
 * <p><b>后端由配置选择（5.4 / R-T5-2）</b>：装配期读
 * {@code rag.generic.provider} 配置项解析生效的后端 ——
 * <b>智能体定义的结构部分不含任何后端标识</b>，
 * 换后端只需改配置，同一份定义无需修改。
 * 配置的后端未注册或在当前环境不可用 → <b>装配期失败</b>并指明不可用，
 * SHALL NOT 静默回退到默认后端。
 * 配置取值与 schema 枚举、与真实后端 id <b>逐字一致</b>。
 *
 * <p><b>未声明即不可用</b>：能力实现可能已注册但当前定义未声明它，
 * 此时所有读写入口抛 {@link IllegalStateException}。
 */
public final class RagCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "rag.generic";

    /** 配置键：检索命中条数上限。 */
    public static final String CONFIG_TOP_K = "topK";

    /** 配置键：注入到提示词的条数上限。 */
    public static final String CONFIG_INJECT_LIMIT = "injectLimit";

    /** 配置键：检索的知识库标识清单。 */
    public static final String CONFIG_KNOWLEDGE_IDS = "knowledgeIds";

    /** 配置键：检索后端选择。 */
    public static final String CONFIG_PROVIDER = "provider";

    /**
     * 配置键：语义检索扩展标识。
     *
     * <p><b>本期范围（tasks.md 7.8）</b>：该键是<b>语义检索扩展的接入点</b> ——
     * 配置它即声明「本智能体的知识检索走语义扩展路径」。
     * 本期<b>不实现本体语义检索算法</b>，只落地<b>声明识别与接入契约</b>：
     * <ul>
     *   <li>未配置 → 检索行为与通用文档检索<b>完全一致</b>，且无额外开销；</li>
     *   <li>配置了 → 装配期解析该扩展；扩展未注册或不可用 → <b>装配期失败</b>
     *       并指明扩展不可用（不静默回退到通用检索）。</li>
     * </ul>
     */
    public static final String CONFIG_SEMANTIC_EXTENSION = "semanticExtension";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code rag.generic} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_TOP_K,
            CONFIG_INJECT_LIMIT,
            CONFIG_KNOWLEDGE_IDS,
            CONFIG_PROVIDER,
            CONFIG_SEMANTIC_EXTENSION);

    /**
     * 后端标识：外部检索服务（HTTP 形态）。
     *
     * <p><b>与 schema 枚举值逐字一致</b> —— 取值来自
     * {@code KnowledgeProviderIds}（标识的唯一来源），
     * {@code CapabilityConfigSchema} 里 {@code rag.generic.provider}
     * 的枚举取值就是这些标识。两者若不一致，装配期解析必然匹配不上任何后端。
     */
    public static final String PROVIDER_HTTP_RETRIEVAL = KnowledgeProviderIds.HTTP_RETRIEVAL;

    /** 后端标识：本地词形检索。 */
    public static final String PROVIDER_LOCAL_LEXICAL = KnowledgeProviderIds.LOCAL_LEXICAL;

    /** 后端标识：未指定 —— 沿用装配期注入的默认后端。 */
    public static final String PROVIDER_DEFAULT = KnowledgeProviderIds.DEFAULT;

    /** 后端标识：内存态参考实现。 */
    public static final String PROVIDER_IN_MEMORY = KnowledgeProviderIds.IN_MEMORY;

    /**
     * 合法的后端标识集合 —— 与 schema 枚举取值同源。
     *
     * <p>「default」与「in-memory」是<b>平台侧内建</b>的标识：
     * {@code default} 表示「不指定，用装配期注入的那个」；
     * {@code in-memory} 表示「用 spi 层的内存态参考实现」。
     * 其余标识指向<b>部署侧注册</b>的后端。
     */
    public static final java.util.Set<String> SUPPORTED_PROVIDERS = java.util.Set.of(
            PROVIDER_HTTP_RETRIEVAL,
            PROVIDER_LOCAL_LEXICAL,
            PROVIDER_DEFAULT,
            PROVIDER_IN_MEMORY);

    /** 默认检索条数上限。 */
    public static final int DEFAULT_TOP_K = 5;

    /** 默认注入条数上限。 */
    public static final int DEFAULT_INJECT_LIMIT = 3;

    /**
     * 知识检索后端注册表 —— 部署侧填充的可用后端。
     *
     * <p>可为空 —— 只有当配置未指定后端（{@code provider} 缺省或为 {@code default}）
     * 时才需要默认后端。配置指定了后端时，<b>只从注册表取</b>。
     */
    private final KnowledgeProviderRegistry registry;

    /** 默认知识检索后端 —— {@code provider} 未指定时使用。 */
    private final KnowledgeProvider defaultProvider;

    /**
     * 语义检索扩展注册表 —— 部署侧登记的语义检索扩展。
     *
     * <p>可为空 —— 只有声明了语义检索扩展时才会用到。
     */
    private final SemanticRetrievalExtensionRegistry semanticExtensions;

    /**
     * 本次装配生效的语义检索扩展 —— 由 {@code semanticExtension} 配置决定。
     *
     * <p>为 {@code null} 表示「未声明语义扩展」——
     * 此时检索走通用文档检索路径，<b>行为与开销与未接入扩展时完全一致</b>。
     */
    private volatile SemanticRetrievalExtension semanticExtension;

    /**
     * 本次装配是否声明并装配了本能力。
     *
     * <p>与记忆能力同构：能力实例长期存活，未声明时必须<b>结构上</b>不可用，
     * 而非「恰好没人调」。
     */
    private volatile boolean assembled;

    /** 检索条数上限；装配期按配置刷新。 */
    private volatile int topK = DEFAULT_TOP_K;

    /** 注入条数上限；装配期按配置刷新。 */
    private volatile int injectLimit = DEFAULT_INJECT_LIMIT;

    /** 装配期声明的知识库标识清单。 */
    private volatile List<String> knowledgeIds = List.of();

    /** 装配期解析出的知识检索后端 —— 由 {@code provider} 配置决定。 */
    private volatile KnowledgeProvider provider;

    /** 最近一次装配的上下文 —— 供运行期降级记录审计。 */
    private volatile CapabilityContext currentContext;

    /**
     * 以给定后端创建 —— 后端由构造注入，配置无法改写。
     *
     * <p><b>何时用这个</b>：只有一个后端的部署，或调用方明确要固定后端。
     * 需要「配置切换后端」时用 {@link #RagCapability(KnowledgeProviderRegistry, KnowledgeProvider)}。
     *
     * @param provider 知识检索后端；不可为 {@code null}
     * @throws IllegalArgumentException 后端为 {@code null} 时抛出
     */
    public RagCapability(KnowledgeProvider provider) {
        this(null, provider);
    }

    /**
     * 以给定注册表与默认后端创建 —— <b>后端可由配置选择</b>（5.4 / R-T5-2）。
     *
     * <p>装配期读 {@code rag.generic.provider} 配置：
     * <ul>
     *   <li>取值命中注册表 → 用该后端；</li>
     *   <li>取值未注册或该后端在当前环境不可用 → <b>装配期失败</b>并指明后端不可用，
     *       SHALL NOT 静默回退到默认后端；</li>
     *   <li>未配置或取值为 {@code default} → 用默认后端。</li>
     * </ul>
     *
     * @param registry       后端注册表；可为空（此时只支持 {@code default} 与构造注入的后端）
     * @param defaultProvider 默认后端；不可为 {@code null}
     * @throws IllegalArgumentException 默认后端为 {@code null} 时抛出
     */
    public RagCapability(KnowledgeProviderRegistry registry, KnowledgeProvider defaultProvider) {
        this(registry, defaultProvider, null);
    }

    /**
     * 以给定注册表、默认后端与语义检索扩展注册表创建。
     *
     * <p><b>语义检索扩展本期只提供接入契约</b>（tasks.md 7.8）——
     * 未声明 {@code rag.generic.semanticExtension} 时，
     * 检索行为与通用文档检索完全一致且无额外开销。
     *
     * @param registry           后端注册表；可为空（此时只支持 {@code default} 与构造注入的后端）
     * @param defaultProvider    默认后端；不可为 {@code null}
     * @param semanticExtensions 语义检索扩展注册表；可为空（此时不可声明语义检索扩展）
     * @throws IllegalArgumentException 默认后端为 {@code null} 时抛出
     */
    public RagCapability(
            KnowledgeProviderRegistry registry,
            KnowledgeProvider defaultProvider,
            SemanticRetrievalExtensionRegistry semanticExtensions) {
        if (defaultProvider == null) {
            throw new IllegalArgumentException("默认知识检索后端不能为空");
        }
        this.registry = registry;
        this.defaultProvider = defaultProvider;
        this.provider = defaultProvider;
        this.semanticExtensions = semanticExtensions;
    }

    /**
     * 返回本能力当前生效的知识检索后端。
     *
     * <p>生效后端由装配期的 {@code provider} 配置决定 ——
     * 换后端时同一份智能体定义无需修改。
     *
     * @return 知识检索后端
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public KnowledgeProvider provider() {
        requireAssembled();
        return provider;
    }

    /**
     * 把一篇文档入库到指定知识库。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param document    待入库文档；不可为 {@code null}
     * @return 入库后的文档（含来源标识）
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
        requireAssembled();
        return provider.ingest(knowledgeId, document);
    }

    /**
     * 按知识库标识检索。
     *
     * <p><b>语义扩展优先</b>：声明了语义检索扩展时走扩展路径，
     * 否则走通用文档检索路径 —— 未声明时行为与开销与通用路径<b>完全一致</b>。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param query       查询文本；不可为空白
     * @return 命中的文档列表，条数不超过生效的 {@code topK}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<KnowledgeDocument> retrieve(String knowledgeId, String query) {
        requireAssembled();
        SemanticRetrievalExtension extension = this.semanticExtension;
        if (extension == null) {
            return provider.retrieve(knowledgeId, query, topK);
        }
        return extension.retrieve(knowledgeId, query, topK);
    }

    /**
     * 检索并把结果注入提示词的固定位置（{@link PromptPriority#RAG}）。
     *
     * <p><b>降级语义</b>：检索失败时<b>不抛异常</b>，
     * 而是记录失败并返回空列表 —— 注入零条检索结果，运行继续。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param query       查询文本；不可为空白
     * @return 被注入的文档列表（已受注入上限约束）；检索失败或无命中时返回空列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<KnowledgeDocument> inject(String knowledgeId, String query) {
        requireAssembled();
        List<KnowledgeDocument> documents;
        try {
            documents = retrieve(knowledgeId, query);
        } catch (RuntimeException failure) {
            // 降级：记录失败 → 无检索结果 → 继续运行。
            auditFailure(knowledgeId, failure);
            return List.of();
        }
        return limited(documents);
    }

    /**
     * 检索并注入<b>装配期声明的全部知识库</b>。
     *
     * <p>注入条数受 {@code injectLimit} 约束 ——
     * 多知识库合并后统一截断。
     *
     * @param query 查询文本；不可为空白
     * @return 被注入的文档列表（已受注入上限约束）；检索失败或无命中时返回空列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<KnowledgeDocument> injectDeclaredKnowledge(String query) {
        requireAssembled();
        List<KnowledgeDocument> merged = new ArrayList<>();
        for (String knowledgeId : knowledgeIds) {
            try {
                merged.addAll(retrieve(knowledgeId, query));
            } catch (RuntimeException failure) {
                // 单个知识库失败 → 记录并跳过该库，其余知识库继续。
                auditFailure(knowledgeId, failure);
            }
        }
        return limited(merged);
    }

    /**
     * 把检索结果贡献为 {@link PromptPriority#RAG} 优先级的提示词片段。
     *
     * @param context     能力执行上下文；不可为 {@code null}
     * @param knowledgeId 知识库标识；不可为空白
     * @param query       查询文本；不可为空白
     * @return 被注入的文档列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<KnowledgeDocument> contributeRetrieval(
            CapabilityContext context, String knowledgeId, String query) {
        List<KnowledgeDocument> documents = inject(knowledgeId, query);
        if (documents.isEmpty()) {
            // 无检索结果 → 不贡献片段（降级为无检索结果继续运行）。
            return List.of();
        }
        StringBuilder builder = new StringBuilder("知识库检索结果（知识库: ")
                .append(knowledgeId)
                .append("）:");
        for (KnowledgeDocument document : documents) {
            builder.append("\n- [来源 ")
                    .append(document.sourceId())
                    .append("] ")
                    .append(document.content());
        }
        context.contributePrompt(PromptPriority.RAG, builder.toString());
        return documents;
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
        this.currentContext = null;
        // 语义检索扩展随装配周期刷新 ——
        // 上一次装配声明过的扩展不得在本次未声明时继续生效。
        this.semanticExtension = null;
    }

    @Override
    public void validate(CapabilityContext context) {
        Integer configuredTopK =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TOP_K);
        if (configuredTopK != null && configuredTopK <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_TOP_K + " 必须为正整数");
        }
        Integer configuredInjectLimit =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_INJECT_LIMIT);
        if (configuredInjectLimit != null && configuredInjectLimit <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_INJECT_LIMIT + " 必须为正整数");
        }
        // provider 配置的取值必须能对应到一个后端 ——
        // 未注册的后端在装配期就失败，而不是等到运行时才发现「这个后端名不认识」。
        //
        // <b>为什么分两步报错</b>：
        // 取值不在已知后端标识集合内 → 拼写错误，给出「只支持哪些」的明确提示；
        // 取值在集合内但部署侧未注册 → 装配期失败并指明后端不可用。
        // 两者都<b>不静默回退</b>。
        //
        // <b>为什么此处不检查后端可用性</b>：可用性由
        // {@link #resolveConfiguredProvider(String)} 判定 ——
        // 它检查的是<b>按配置解析出来的那个后端</b>。
        // 若在此处检查字段 {@code this.provider}，检查的仍是
        // 「构造注入的默认后端」或「上一轮装配的残留后端」，
        // 与本次配置无关 ——
        // 于是「默认后端不可用、但配置指向可用后端」这种
        // <b>降级场景</b>（RAG 服务宕机时切到 local-lexical）会被误杀。
        String configuredProvider =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_PROVIDER, PROVIDER_DEFAULT);
        boolean knownBackend = SUPPORTED_PROVIDERS.contains(configuredProvider)
                || (registry != null && registry.registeredProviderIds().contains(configuredProvider));
        if (!knownBackend) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PROVIDER + " 只支持 "
                            + SUPPORTED_PROVIDERS + " 或已注册的后端，收到: " + configuredProvider);
        }
        // 配置指定的后端必须已注册且在当前环境可用 ——
        // 不可用即装配期失败，SHALL NOT 静默回退到默认后端。
        resolveConfiguredProvider(configuredProvider);
        // 语义检索扩展：声明了就必须能解析到已注册且可用的扩展 ——
        // 解析不到即装配期失败，不静默回退到通用文档检索
        // （否则用户以为在用语义检索，实际跑的是普通检索，系统还不吭声）。
        resolveConfiguredSemanticExtension(
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_SEMANTIC_EXTENSION, null));
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        Integer configuredTopK =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TOP_K);
        this.topK = configuredTopK == null ? DEFAULT_TOP_K : configuredTopK;
        Integer configuredInjectLimit =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_INJECT_LIMIT);
        this.injectLimit = configuredInjectLimit == null ? DEFAULT_INJECT_LIMIT : configuredInjectLimit;
        this.knowledgeIds = readKnowledgeIds(context);
        // 后端由 provider 配置决定 —— 换后端时同一份定义无需修改。
        String configuredProvider =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_PROVIDER, PROVIDER_DEFAULT);
        this.provider = resolveConfiguredProvider(configuredProvider);
        this.semanticExtension = resolveConfiguredSemanticExtension(
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_SEMANTIC_EXTENSION, null));
        this.currentContext = context;
        this.assembled = true;
    }

    /**
     * 按配置解析生效的语义检索扩展。
     *
     * <p><b>未声明 → 返回 {@code null}</b>：检索行为与通用文档检索<b>完全一致</b>，
     * 且不产生任何额外开销 —— 「未声明即无行为」这条保证因此得以保持。
     *
     * <p><b>声明了但解析不到 → 抛异常</b>：
     * 未注册或不可用都<b>不静默回退</b>到通用检索。
     *
     * @param configuredExtension 配置的扩展标识；未声明时为 {@code null}
     * @return 生效的扩展；未声明时返回 {@code null}
     * @throws IllegalStateException 声明的扩展未注册或不可用时抛出
     */
    private SemanticRetrievalExtension resolveConfiguredSemanticExtension(
            String configuredExtension) {
        if (configuredExtension == null || configuredExtension.isBlank()) {
            return null;
        }
        if (semanticExtensions == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的语义检索扩展在当前环境不可用: "
                            + configuredExtension + "（未注册任何语义检索扩展，装配失败，不做静默回退）");
        }
        SemanticRetrievalExtension extension = semanticExtensions.find(configuredExtension);
        if (extension == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的语义检索扩展在当前环境不可用: "
                            + configuredExtension + "（未注册，已注册: "
                            + semanticExtensions.registeredIds() + "，装配失败，不做静默回退）");
        }
        if (!extension.available()) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的语义检索扩展在当前环境不可用: "
                            + configuredExtension + "（扩展报告自身不可用，装配失败，不做静默回退）");
        }
        return extension;
    }

    /**
     * 返回本次装配生效的语义检索扩展。
     *
     * @return 语义检索扩展；未声明时返回 {@code null}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public SemanticRetrievalExtension semanticExtension() {
        requireAssembled();
        return semanticExtension;
    }

    /**
     * 按配置解析生效的知识检索后端。
     *
     * <p><b>不静默回退</b>：配置指定的后端未注册或不可用 → 直接抛异常，
     * 绝不改用默认后端 —— 否则用户改了配置却仍跑在旧后端上，系统还不吭声。
     *
     * @param configuredProvider 配置的 {@code provider} 取值；不可为 {@code null}
     * @return 生效的知识检索后端
     * @throws IllegalStateException 配置指定的后端未注册或不可用时抛出
     */
    private KnowledgeProvider resolveConfiguredProvider(String configuredProvider) {
        if (PROVIDER_DEFAULT.equals(configuredProvider)) {
            KnowledgeProvider effective = effectiveDefaultProvider();
            if (!effective.available()) {
                throw new IllegalStateException(
                        "能力 " + CAPABILITY_ID + " 的默认知识检索后端在当前环境不可用: "
                                + effective.id() + "（装配失败，不做静默回退）");
            }
            return effective;
        }
        if (PROVIDER_IN_MEMORY.equals(configuredProvider)) {
            return new io.github.itaudio.agentplatform.spi.knowledge.InMemoryKnowledgeProvider();
        }
        if (registry == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的知识检索后端在当前环境不可用: "
                            + configuredProvider + "（未注册任何后端，装配失败，不做静默回退）");
        }
        // registry.resolve 会在未注册或不可用时抛出并指明不可用 —— 不回退。
        return registry.resolve(configuredProvider);
    }

    /**
     * 返回<b>当前生效的默认后端</b>。
     *
     * <p><b>为什么不是「构造注入的那个」</b>：
     * 部署侧通过端口选定了具体实现（如 pgvector）时，
     * 那个实现必须成为 {@code provider: default} 的实际所指 ——
     * 否则「部署配置选了 pgvector」与「能力实际用本地词形检索」
     * 会同时成立，配置写了却不生效，
     * 而症状（检索结果为空）远离病因（配置没接上）。
     *
     * <p><b>优先级</b>：部署级默认（端口绑定写入）优先于构造注入的默认后端 ——
     * 前者是<b>本次部署</b>的选择，后者只是<b>兜底</b>。
     *
     * @return 生效的默认后端
     */
    private KnowledgeProvider effectiveDefaultProvider() {
        if (registry != null) {
            Optional<KnowledgeProvider> deploymentDefault = registry.deploymentDefault();
            if (deploymentDefault.isPresent()) {
                return deploymentDefault.get();
            }
        }
        return defaultProvider;
    }

    /**
     * 按注入上限截断文档列表。
     *
     * @param documents 命中文档
     * @return 截断后的不可变列表
     */
    private List<KnowledgeDocument> limited(List<KnowledgeDocument> documents) {
        return List.copyOf(documents.subList(0, Math.min(injectLimit, documents.size())));
    }

    /**
     * 读取装配期声明的知识库标识清单。
     *
     * @param context 能力执行上下文
     * @return 知识库标识清单；未声明时返回空列表
     */
    private List<String> readKnowledgeIds(CapabilityContext context) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_KNOWLEDGE_IDS);
        if (!(configured instanceof List<?> values)) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !ids.contains(text)) {
                ids.add(text);
            }
        }
        return List.copyOf(ids);
    }

    /**
     * 记录一次检索失败。
     *
     * @param knowledgeId 知识库标识
     * @param failure     失败原因
     */
    private void auditFailure(String knowledgeId, RuntimeException failure) {
        CapabilityContext context = currentContext;
        if (context == null) {
            return;
        }
        context.audit().record(
                "rag.retrieve.failed",
                "知识库 " + knowledgeId + " 检索失败，已降级为无检索结果继续运行: "
                        + failure.getMessage());
    }

    /**
     * 断言本能力已被装配（定义声明了它）。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，不得产生任何检索行为");
        }
    }

    /**
     * 返回本能力是否已被装配。
     *
     * @return 已装配返回 {@code true}
     */
    public boolean assembled() {
        return assembled;
    }

    /**
     * 返回当前生效的注入条数上限。
     *
     * @return 注入条数上限
     */
    public int injectLimit() {
        return injectLimit;
    }

    /**
     * 返回当前生效的检索条数上限。
     *
     * @return 检索条数上限
     */
    public int topK() {
        return topK;
    }

    /**
     * 返回装配期声明的知识库标识清单。
     *
     * @return 知识库标识清单
     */
    public List<String> declaredKnowledgeIds() {
        return knowledgeIds;
    }
}
