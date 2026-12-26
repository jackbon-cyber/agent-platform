package io.github.itaudio.agentplatform.core.port;

import io.github.itaudio.agentplatform.adapter.audit.file.FileAuditSinkAdapter;
import io.github.itaudio.agentplatform.adapter.audit.local.LocalAuditSinkAdapter;
import io.github.itaudio.agentplatform.adapter.config.file.FileConfigAdapter;
import io.github.itaudio.agentplatform.adapter.config.http.HttpConfigSourceAdapter;
import io.github.itaudio.agentplatform.adapter.config.http.HttpMcpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.config.http.HttpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.config.local.LocalMcpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.config.local.LocalRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.eval.file.FileEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.http.HttpEvalJudgeAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.RuleEvalJudgeAdapter;
import io.github.itaudio.agentplatform.adapter.intent.fallback.FallbackIntentResolver;
import io.github.itaudio.agentplatform.adapter.intent.rule.RuleTableIntentResolver;
import io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaHttpClient;
import io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.http.HttpRetrievalAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.http.JacksonRetrievalJsonCodec;
import io.github.itaudio.agentplatform.adapter.knowledge.http.RetrievalServiceClient;
import io.github.itaudio.agentplatform.adapter.memory.mem0.JacksonMem0JsonCodec;
import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0SemanticHttpClient;
import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0SemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.memory.InMemorySemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorSemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus;
import io.github.itaudio.agentplatform.adapter.message.kafka.KafkaMessageBus;
import io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus;
import io.github.itaudio.agentplatform.adapter.message.rocketmq.RocketMqMessageBus;
import io.github.itaudio.agentplatform.adapter.metrics.http.PrometheusMetricsSourceAdapter;
import io.github.itaudio.agentplatform.adapter.metrics.local.LocalMetricsSourceAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.FallbackIntentReasoningAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.LlmIntentReasoningAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.postgres.PgExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.postgres.PostgresExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryProvenanceAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorProvenanceAdapter;
import io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider;
import io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider;
import io.github.itaudio.agentplatform.adapter.orchestration.mcp.FallbackMcpToolInvoker;
import io.github.itaudio.agentplatform.adapter.orchestration.mcp.McpToolInvokerAdapter;
import io.github.itaudio.agentplatform.adapter.orchestration.skill.FallbackSkillExecutionAdapter;
import io.github.itaudio.agentplatform.adapter.orchestration.skill.InMemorySkillExecutionAdapter;
import io.github.itaudio.agentplatform.adapter.orchestration.subagent.FallbackSubAgentExecutor;
import io.github.itaudio.agentplatform.adapter.orchestration.subagent.InProcessSubAgentExecutor;
import io.github.itaudio.agentplatform.adapter.security.http.HttpThreatScannerAdapter;
import io.github.itaudio.agentplatform.adapter.security.local.LocalThreatScannerAdapter;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 端口实现清单 —— 平台<b>已实现</b>的端口实现的唯一权威表。
 *
 * <p><b>它是「哪些实现可被装配期选中」的唯一来源</b>：
 * {@link DefaultPortRegistry} 从本清单取候选实现，
 * 部署侧按配置从中挑选并实例化。
 * 新增实现必须登记到这里 —— 否则它不会被装配到，
 * 且没有任何测试会失败（那正是本清单要防的缺陷形态）。
 *
 * <p><b>为什么是显式清单而不是反射扫描</b>：
 * 反射扫描在构建期不可读 —— 「平台到底支持哪些实现」这件事
 * 会变成运行期才能回答的问题。
 * 显式清单让这个问题有确定的、可断言的答案。
 *
 * <p><b>优先级约定</b>：
 * <ul>
 *   <li>非降级实现：{@code 10}、{@code 20}、{@code 30} …（数值小者优先）；</li>
 *   <li>降级实现：{@code 900}、{@code 910} …（<b>严格大于</b>所有非降级实现）。</li>
 * </ul>
 * 同一端口内的相对次序表达「谁更接近生产可用」——
 * 例如消息总线的顺序是 kafka → rocketmq → file，
 * 表达的是「分布式优先，本地文件次之」。
 *
 * <p><b>降级实现必须显式登记</b>：
 * 降级实现的存在意义是「依赖不可用时服务仍可继续」，
 * 但降级绝不能<b>静默</b>发生 ——
 * 注册表据此保证降级实现排在非降级实现之后，
 * 装配快照据此记录降级事实。
 *
 * <p><b>零框架依赖</b>：本类只用 JDK 类型与平台自身的契约/实现类，
 * 不出现 Spring —— 装配时机的判断属于部署侧，不属于本清单。
 */
public final class PortImplementationCatalog {

    /** 实现参数键 —— 外部服务地址。 */
    public static final String PARAM_BASE_URI = "base-uri";

    /** 实现参数键 —— broker 地址列表（逗号分隔）。 */
    public static final String PARAM_BOOTSTRAP_SERVERS = "bootstrap-servers";

    /** 实现参数键 —— 名字服务器地址。 */
    public static final String PARAM_NAME_SERVER = "name-server";

    /** 实现参数键 —— 模型服务地址。 */
    public static final String PARAM_ENDPOINT = "endpoint";

    /** 实现参数键 —— 访问密钥。 */
    public static final String PARAM_API_KEY = "api-key";

    /** 实现参数键 —— 向量维度。 */
    public static final String PARAM_VECTOR_DIMENSION = "vector-dimension";

    /** 实现参数键 —— 嵌入向量维度。 */
    public static final String PARAM_EMBEDDING_DIMENSION = "embedding-dimension";

    /** 实现参数键 —— 目录路径。 */
    public static final String PARAM_DIRECTORY = "directory";

    /** 实现参数键 —— 文件路径。 */
    public static final String PARAM_FILE = "file";

    /** 实现参数键 —— 归档文件路径。 */
    public static final String PARAM_ARCHIVE_FILE = "archive-file";

    /** 实现参数键 —— 数据库连接串。 */
    public static final String PARAM_JDBC_URL = "jdbc-url";

    /** 实现参数键 —— 数据库用户名。 */
    public static final String PARAM_JDBC_USERNAME = "jdbc-username";

    /** 实现参数键 —— 数据库口令。 */
    public static final String PARAM_JDBC_PASSWORD = "jdbc-password";

    /** 实现参数键 —— 模型标识 —— 意图推理实现指定用哪个模型。 */
    public static final String PARAM_MODEL_NAME = "model-name";

    /** 默认模型标识 —— 意图推理实现未显式配置时使用。 */
    public static final String DEFAULT_MODEL_NAME = "default";

    /**
     * 默认向量维度 —— 未配置时使用。
     *
     * <p><b>为什么是 1536 而不是更小的值</b>：
     * 迁移脚本 {@code V1__agent_platform_memory.sql} 与
     * {@code V2__agent_platform_knowledge.sql} 都把 {@code embedding} 列声明为
     * {@code vector(1536)}，而 pgvector 实现会在构造期<b>拒绝</b>维度不一致的实例。
     * 若这里的默认值与迁移脚本不一致，
     * 「未显式配置维度」的部署会在实例供给阶段失败 ——
     * 而端口解析器把供给失败记为降级事实并<b>静默切到降级实现</b>，
     * 于是「配置选了 pgvector」与「实际跑的是内存态检索」会同时成立，
     * 且没有任何报错指向「维度对不上」。
     * 因此默认值必须与迁移脚本<b>逐字一致</b>。
     */
    public static final int DEFAULT_VECTOR_DIMENSION = 1536;

    /**
     * 默认嵌入向量维度 —— 未配置时使用。
     *
     * <p><b>同样必须与迁移脚本一致</b> —— 理由同
     * {@link #DEFAULT_VECTOR_DIMENSION}。
     */
    public static final int DEFAULT_EMBEDDING_DIMENSION = 1536;

    private PortImplementationCatalog() {
    }

    /**
     * 返回「实现标识 → 实现描述」的清单。
     *
     * <p><b>为什么描述里的能力维度是空的</b>：
     * 能力维度里有<b>实例派生</b>的值（向量维度来自嵌入策略）。
     * 装配期在没有实例时只能留空 ——
     * 真实取值在实例产出后由装配器读取并校验。
     *
     * @return 实现描述清单
     */
    public static List<PortImplementationDescriptor> descriptors() {
        List<PortImplementationDescriptor> descriptors = new ArrayList<>(38);
        descriptors.add(normal(HttpModelProvider.IMPLEMENTATION_ID, HttpModelProvider.PORT_ID, 10));
        descriptors.add(degraded(FixedResponseModelProvider.IMPLEMENTATION_ID,
                FixedResponseModelProvider.PORT_ID, 900));
        descriptors.add(normal(KafkaMessageBus.IMPLEMENTATION_ID, KafkaMessageBus.PORT_ID, 10));
        descriptors.add(normal(RocketMqMessageBus.IMPLEMENTATION_ID, RocketMqMessageBus.PORT_ID, 20));
        descriptors.add(normal(FileMessageBus.IMPLEMENTATION_ID, FileMessageBus.PORT_ID, 30));
        descriptors.add(degraded(InMemoryMessageBus.IMPLEMENTATION_ID, InMemoryMessageBus.PORT_ID, 900));
        descriptors.add(normal(PgVectorRetrieverAdapter.IMPLEMENTATION_ID,
                PgVectorRetrieverAdapter.PORT_ID, 10));
        descriptors.add(normal(ChromaRetrieverAdapter.IMPLEMENTATION_ID,
                ChromaRetrieverAdapter.PORT_ID, 20));
        descriptors.add(normal(HttpRetrievalAdapter.IMPLEMENTATION_ID,
                HttpRetrievalAdapter.PORT_ID, 30));
        descriptors.add(degraded(LocalLexicalRetrieverAdapter.IMPLEMENTATION_ID,
                LocalLexicalRetrieverAdapter.PORT_ID, 900));
        descriptors.add(degraded(InMemoryRetrieverAdapter.IMPLEMENTATION_ID,
                InMemoryRetrieverAdapter.PORT_ID, 910));
        descriptors.add(normal(PgVectorIndexerAdapter.IMPLEMENTATION_ID,
                PgVectorIndexerAdapter.PORT_ID, 10));
        descriptors.add(degraded(InMemoryIndexerAdapter.IMPLEMENTATION_ID,
                InMemoryIndexerAdapter.PORT_ID, 900));
        descriptors.add(normal(PgVectorSemanticMemoryAdapter.IMPLEMENTATION_ID,
                PgVectorSemanticMemoryAdapter.PORT_ID, 10));
        descriptors.add(normal(Mem0SemanticMemoryAdapter.IMPLEMENTATION_ID,
                Mem0SemanticMemoryAdapter.PORT_ID, 20));
        descriptors.add(degraded(InMemorySemanticMemoryAdapter.IMPLEMENTATION_ID,
                InMemorySemanticMemoryAdapter.PORT_ID, 900));
        descriptors.add(normal(HttpConfigSourceAdapter.IMPLEMENTATION_ID,
                HttpConfigSourceAdapter.PORT_ID, 10));
        descriptors.add(degraded(FileConfigAdapter.IMPLEMENTATION_ID, FileConfigAdapter.PORT_ID, 900));
        descriptors.add(normal(HttpRegistryAdapter.IMPLEMENTATION_ID, HttpRegistryAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalRegistryAdapter.IMPLEMENTATION_ID, LocalRegistryAdapter.PORT_ID, 900));
        descriptors.add(normal(HttpMcpRegistryAdapter.IMPLEMENTATION_ID, HttpMcpRegistryAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalMcpRegistryAdapter.IMPLEMENTATION_ID, LocalMcpRegistryAdapter.PORT_ID, 900));
        descriptors.add(normal(FileAuditSinkAdapter.IMPLEMENTATION_ID, FileAuditSinkAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalAuditSinkAdapter.IMPLEMENTATION_ID, LocalAuditSinkAdapter.PORT_ID, 900));
        descriptors.add(normal(FileEvalDatasetAdapter.IMPLEMENTATION_ID,
                FileEvalDatasetAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalEvalDatasetAdapter.IMPLEMENTATION_ID,
                LocalEvalDatasetAdapter.PORT_ID, 900));
        descriptors.add(normal(HttpEvalJudgeAdapter.IMPLEMENTATION_ID, HttpEvalJudgeAdapter.PORT_ID, 10));
        descriptors.add(degraded(RuleEvalJudgeAdapter.IMPLEMENTATION_ID, RuleEvalJudgeAdapter.PORT_ID, 900));
        descriptors.add(normal(PrometheusMetricsSourceAdapter.IMPLEMENTATION_ID,
                PrometheusMetricsSourceAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalMetricsSourceAdapter.IMPLEMENTATION_ID,
                LocalMetricsSourceAdapter.PORT_ID, 900));
        descriptors.add(normal(HttpThreatScannerAdapter.IMPLEMENTATION_ID,
                HttpThreatScannerAdapter.PORT_ID, 10));
        descriptors.add(degraded(LocalThreatScannerAdapter.IMPLEMENTATION_ID,
                LocalThreatScannerAdapter.PORT_ID, 900));
        descriptors.add(normal(RuleTableIntentResolver.IMPLEMENTATION_ID,
                RuleTableIntentResolver.PORT_ID, 10));
        descriptors.add(degraded(FallbackIntentResolver.IMPLEMENTATION_ID,
                FallbackIntentResolver.PORT_ID, 900));
        descriptors.add(normal(McpToolInvokerAdapter.IMPLEMENTATION_ID,
                McpToolInvokerAdapter.PORT_ID, 10));
        descriptors.add(degraded(FallbackMcpToolInvoker.IMPLEMENTATION_ID,
                FallbackMcpToolInvoker.PORT_ID, 900));
        descriptors.add(normal(InMemorySkillExecutionAdapter.IMPLEMENTATION_ID,
                InMemorySkillExecutionAdapter.PORT_ID, 10));
        descriptors.add(degraded(FallbackSkillExecutionAdapter.IMPLEMENTATION_ID,
                FallbackSkillExecutionAdapter.PORT_ID, 900));
        descriptors.add(normal(InProcessSubAgentExecutor.IMPLEMENTATION_ID,
                InProcessSubAgentExecutor.PORT_ID, 10));
        descriptors.add(degraded(FallbackSubAgentExecutor.IMPLEMENTATION_ID,
                FallbackSubAgentExecutor.PORT_ID, 900));
        // 心智状态 —— 生产实现走 pgvector，内存态是降级实现。
        descriptors.add(normal(PgVectorMindStateAdapter.IMPLEMENTATION_ID,
                PgVectorMindStateAdapter.PORT_ID, 10));
        descriptors.add(degraded(InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                InMemoryMindStateAdapter.PORT_ID, 900));
        // 执行单元 —— 生产实现走 PostgreSQL 执行事实表；内存态是降级实现（不跨进程存活）。
        descriptors.add(normal(PostgresExecutionUnitAdapter.IMPLEMENTATION_ID,
                PostgresExecutionUnitAdapter.PORT_ID, 10));
        descriptors.add(degraded(InMemoryExecutionUnitAdapter.IMPLEMENTATION_ID,
                InMemoryExecutionUnitAdapter.PORT_ID, 900));
        // 溯源 —— 与心智状态共用同一套存储，因此两侧的实现形态必须成对存在。
        descriptors.add(normal(PgVectorProvenanceAdapter.IMPLEMENTATION_ID,
                PgVectorProvenanceAdapter.PORT_ID, 10));
        descriptors.add(degraded(InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                InMemoryProvenanceAdapter.PORT_ID, 900));
        // 意图推理 —— 模型推理是生产实现，规则兜底是降级实现。
        descriptors.add(normal(LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                LlmIntentReasoningAdapter.PORT_ID, 10));
        descriptors.add(degraded(FallbackIntentReasoningAdapter.IMPLEMENTATION_ID,
                FallbackIntentReasoningAdapter.PORT_ID, 900));
        return List.copyOf(descriptors);
    }

    /**
     * 返回「实现标识 → 实例工厂」的清单。
     *
     * <p><b>工厂的参数是部署期事实</b>：地址、口令、维度、路径。
     * 各实现在自己的工厂里解析与校验 ——
     * 缺参数时报错的信息最贴近病因。
     *
     * @param scopeResolver 作用域解析器 —— 记忆类实现需要它来绑定当前租户
     * @return 实现标识 → 工厂 的映射
     */
    public static Map<String, PortImplementationFactory> factories(ScopeResolver scopeResolver) {
        Map<String, PortImplementationFactory> factories = new LinkedHashMap<>();
        factories.put(HttpModelProvider.IMPLEMENTATION_ID,
                parameters -> new HttpModelProvider(
                        required(parameters, PARAM_ENDPOINT),
                        parameters.getOrDefault(PARAM_API_KEY, "")));
        factories.put(FixedResponseModelProvider.IMPLEMENTATION_ID,
                parameters -> new FixedResponseModelProvider());
        factories.put(KafkaMessageBus.IMPLEMENTATION_ID,
                parameters -> new KafkaMessageBus(requiredList(parameters, PARAM_BOOTSTRAP_SERVERS)));
        factories.put(RocketMqMessageBus.IMPLEMENTATION_ID,
                parameters -> new RocketMqMessageBus(required(parameters, PARAM_NAME_SERVER)));
        factories.put(FileMessageBus.IMPLEMENTATION_ID,
                parameters -> new FileMessageBus(requiredPath(parameters, PARAM_DIRECTORY)));
        factories.put(InMemoryMessageBus.IMPLEMENTATION_ID, parameters -> new InMemoryMessageBus());
        factories.put(PgVectorRetrieverAdapter.IMPLEMENTATION_ID,
                parameters -> new PgVectorRetrieverAdapter(
                        retrieverConnectionProvider(parameters), embeddingStrategyOf(parameters)));
        factories.put(ChromaRetrieverAdapter.IMPLEMENTATION_ID,
                parameters -> new ChromaRetrieverAdapter(
                        new ChromaHttpClient(
                                URI.create(required(parameters, PARAM_BASE_URI)),
                                parameters.getOrDefault(PARAM_API_KEY, "")),
                        embeddingStrategyOf(parameters)));
        factories.put(HttpRetrievalAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpRetrievalAdapter(
                        new RetrievalServiceClient(
                                URI.create(required(parameters, PARAM_BASE_URI)),
                                parameters.getOrDefault(PARAM_API_KEY, ""),
                                new JacksonRetrievalJsonCodec()),
                        intParameter(parameters, PARAM_VECTOR_DIMENSION, DEFAULT_VECTOR_DIMENSION)));
        factories.put(LocalLexicalRetrieverAdapter.IMPLEMENTATION_ID,
                parameters -> new LocalLexicalRetrieverAdapter());
        factories.put(InMemoryRetrieverAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemoryRetrieverAdapter(
                        intParameter(parameters, PARAM_VECTOR_DIMENSION, DEFAULT_VECTOR_DIMENSION)));
        factories.put(PgVectorIndexerAdapter.IMPLEMENTATION_ID,
                parameters -> new PgVectorIndexerAdapter(
                        indexerConnectionProvider(parameters), embeddingStrategyOf(parameters)));
        factories.put(InMemoryIndexerAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemoryIndexerAdapter());
        factories.put(PgVectorSemanticMemoryAdapter.IMPLEMENTATION_ID,
                parameters -> new PgVectorSemanticMemoryAdapter(
                        scopeResolver,
                        longTermConnectionProvider(parameters),
                        intParameter(parameters, PARAM_VECTOR_DIMENSION, DEFAULT_VECTOR_DIMENSION)));
        factories.put(Mem0SemanticMemoryAdapter.IMPLEMENTATION_ID,
                parameters -> new Mem0SemanticMemoryAdapter(
                        new Mem0SemanticHttpClient(
                                URI.create(required(parameters, PARAM_BASE_URI)),
                                parameters.getOrDefault(PARAM_API_KEY, ""),
                                new JacksonMem0JsonCodec()),
                        scopeResolver,
                        embeddingStrategyOf(parameters)));
        factories.put(InMemorySemanticMemoryAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemorySemanticMemoryAdapter(scopeResolver));
        factories.put(HttpConfigSourceAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpConfigSourceAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(FileConfigAdapter.IMPLEMENTATION_ID,
                parameters -> new FileConfigAdapter(requiredPath(parameters, PARAM_FILE)));
        factories.put(HttpRegistryAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpRegistryAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(LocalRegistryAdapter.IMPLEMENTATION_ID, parameters -> new LocalRegistryAdapter());
        factories.put(HttpMcpRegistryAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpMcpRegistryAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(LocalMcpRegistryAdapter.IMPLEMENTATION_ID,
                parameters -> new LocalMcpRegistryAdapter());
        factories.put(FileAuditSinkAdapter.IMPLEMENTATION_ID,
                parameters -> new FileAuditSinkAdapter(
                        requiredPath(parameters, PARAM_FILE),
                        requiredPath(parameters, PARAM_ARCHIVE_FILE)));
        factories.put(LocalAuditSinkAdapter.IMPLEMENTATION_ID, parameters -> new LocalAuditSinkAdapter());
        factories.put(FileEvalDatasetAdapter.IMPLEMENTATION_ID,
                parameters -> new FileEvalDatasetAdapter(requiredPath(parameters, PARAM_DIRECTORY)));
        factories.put(LocalEvalDatasetAdapter.IMPLEMENTATION_ID,
                parameters -> new LocalEvalDatasetAdapter());
        factories.put(HttpEvalJudgeAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpEvalJudgeAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(RuleEvalJudgeAdapter.IMPLEMENTATION_ID, parameters -> new RuleEvalJudgeAdapter());
        factories.put(PrometheusMetricsSourceAdapter.IMPLEMENTATION_ID,
                parameters -> new PrometheusMetricsSourceAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(LocalMetricsSourceAdapter.IMPLEMENTATION_ID,
                parameters -> new LocalMetricsSourceAdapter());
        factories.put(HttpThreatScannerAdapter.IMPLEMENTATION_ID,
                parameters -> new HttpThreatScannerAdapter(required(parameters, PARAM_BASE_URI)));
        factories.put(LocalThreatScannerAdapter.IMPLEMENTATION_ID,
                parameters -> new LocalThreatScannerAdapter());
        factories.put(RuleTableIntentResolver.IMPLEMENTATION_ID,
                parameters -> new RuleTableIntentResolver(List.of()));
        factories.put(FallbackIntentResolver.IMPLEMENTATION_ID,
                parameters -> new FallbackIntentResolver());
        factories.put(McpToolInvokerAdapter.IMPLEMENTATION_ID,
                parameters -> new McpToolInvokerAdapter(
                        new io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory()));
        factories.put(FallbackMcpToolInvoker.IMPLEMENTATION_ID,
                parameters -> new FallbackMcpToolInvoker());
        factories.put(InMemorySkillExecutionAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemorySkillExecutionAdapter(Map.of()));
        factories.put(FallbackSkillExecutionAdapter.IMPLEMENTATION_ID,
                parameters -> new FallbackSkillExecutionAdapter());
        factories.put(InProcessSubAgentExecutor.IMPLEMENTATION_ID,
                parameters -> new InProcessSubAgentExecutor(
                        request -> "子智能体 " + request.subAgentName() + " 未配置执行逻辑"));
        factories.put(FallbackSubAgentExecutor.IMPLEMENTATION_ID,
                parameters -> new FallbackSubAgentExecutor());
        factories.put(PgVectorMindStateAdapter.IMPLEMENTATION_ID,
                parameters -> new PgVectorMindStateAdapter(
                        scopeResolver, mindStateConnectionProvider(parameters)));
        factories.put(InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemoryMindStateAdapter(scopeResolver));
        factories.put(PgVectorProvenanceAdapter.IMPLEMENTATION_ID,
                parameters -> new PgVectorProvenanceAdapter(
                        provenanceConnectionProvider(parameters)));
        factories.put(InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemoryProvenanceAdapter());
        // 执行单元 —— 生产实现走 PostgreSQL 执行事实表；内存态是降级实现。
        // 租户过滤从作用域解析器取得：与既有记忆类实现同一口径，
        // 调用方没有传入租户的机会。
        factories.put(PostgresExecutionUnitAdapter.IMPLEMENTATION_ID,
                parameters -> new PostgresExecutionUnitAdapter(new PgExecutionStore(
                        executionConnectionProvider(parameters),
                        () -> scopeResolver.currentScope().tenantId(),
                        Clock.systemUTC())));
        factories.put(InMemoryExecutionUnitAdapter.IMPLEMENTATION_ID,
                parameters -> new InMemoryExecutionUnitAdapter(
                        new InMemoryExecutionStore(
                                scopeResolver.currentScope().tenantId())));
        factories.put(LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                parameters -> new LlmIntentReasoningAdapter(
                        () -> modelProviderOf(parameters),
                        parameters.getOrDefault(PARAM_MODEL_NAME, DEFAULT_MODEL_NAME)));
        factories.put(FallbackIntentReasoningAdapter.IMPLEMENTATION_ID,
                parameters -> new FallbackIntentReasoningAdapter());
        return Map.copyOf(factories);
    }

    /**
     * 返回「实现标识 → 所需参数键清单」。
     *
     * <p><b>它回答「这个实现要配什么」</b>：
     * 部署侧据此知道「没配这些参数就别注册这个实现」，
     * 从而避免启动期报「参数缺失」这种本可预防的失败。
     *
     * @return 实现标识 → 必需参数键清单的映射
     */
    public static Map<String, List<String>> requiredParameters() {
        Map<String, List<String>> required = new LinkedHashMap<>();
        required.put(HttpModelProvider.IMPLEMENTATION_ID, List.of(PARAM_ENDPOINT));
        required.put(KafkaMessageBus.IMPLEMENTATION_ID, List.of(PARAM_BOOTSTRAP_SERVERS));
        required.put(RocketMqMessageBus.IMPLEMENTATION_ID, List.of(PARAM_NAME_SERVER));
        required.put(FileMessageBus.IMPLEMENTATION_ID, List.of(PARAM_DIRECTORY));
        required.put(PgVectorRetrieverAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(PgVectorIndexerAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(ChromaRetrieverAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(HttpRetrievalAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(PgVectorSemanticMemoryAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(PostgresExecutionUnitAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(Mem0SemanticMemoryAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(HttpConfigSourceAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(FileConfigAdapter.IMPLEMENTATION_ID, List.of(PARAM_FILE));
        required.put(HttpRegistryAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(HttpMcpRegistryAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(FileAuditSinkAdapter.IMPLEMENTATION_ID, List.of(PARAM_FILE, PARAM_ARCHIVE_FILE));
        required.put(FileEvalDatasetAdapter.IMPLEMENTATION_ID, List.of(PARAM_DIRECTORY));
        required.put(HttpEvalJudgeAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(PrometheusMetricsSourceAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(HttpThreatScannerAdapter.IMPLEMENTATION_ID, List.of(PARAM_BASE_URI));
        required.put(PgVectorMindStateAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(PgVectorProvenanceAdapter.IMPLEMENTATION_ID, List.of(PARAM_JDBC_URL));
        required.put(LlmIntentReasoningAdapter.IMPLEMENTATION_ID, List.of(PARAM_ENDPOINT));
        return Map.copyOf(required);
    }

    /**
     * 返回「端口标识 → 该端口的实现标识清单」的映射。
     *
     * @return 端口标识 → 实现标识清单
     */
    public static Map<String, List<String>> implementationsByPort() {
        Map<String, List<String>> byPort = new LinkedHashMap<>();
        for (PortImplementationDescriptor descriptor : descriptors()) {
            byPort.computeIfAbsent(descriptor.portId(), portId -> new ArrayList<>())
                    .add(descriptor.id());
        }
        Map<String, List<String>> immutable = new LinkedHashMap<>();
        byPort.forEach((portId, ids) -> immutable.put(portId, List.copyOf(ids)));
        return Map.copyOf(immutable);
    }

    /**
     * 构造非降级实现的描述。
     *
     * @param implementationId 实现标识
     * @param portId           端口标识
     * @param priority         优先级
     * @return 实现描述
     */
    private static PortImplementationDescriptor normal(
            String implementationId, String portId, int priority) {
        return new PortImplementationDescriptor(implementationId, portId, null, false, priority);
    }

    /**
     * 构造降级实现的描述。
     *
     * @param implementationId 实现标识
     * @param portId           端口标识
     * @param priority         优先级；必须严格大于同端口的非降级实现
     * @return 实现描述
     */
    private static PortImplementationDescriptor degraded(
            String implementationId, String portId, int priority) {
        return new PortImplementationDescriptor(implementationId, portId, null, true, priority);
    }

    /**
     * 读取必填参数。
     *
     * @param parameters 参数映射
     * @param key        参数键
     * @return 参数值
     * @throws IllegalStateException 参数缺失时抛出
     */
    private static String required(Map<String, String> parameters, String key) {
        String value = parameters == null ? null : parameters.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("端口实现缺少必填参数: " + key
                    + "（该参数决定实现如何连接外部依赖，未配置时该实现在当前环境不可用）");
        }
        return value.trim();
    }

    /**
     * 读取必填的逗号分隔参数列表。
     *
     * @param parameters 参数映射
     * @param key        参数键
     * @return 参数值列表
     * @throws IllegalStateException 参数缺失或为空时抛出
     */
    private static List<String> requiredList(Map<String, String> parameters, String key) {
        String value = required(parameters, key);
        List<String> values = new ArrayList<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        if (values.isEmpty()) {
            throw new IllegalStateException("端口实现参数为空: " + key);
        }
        return List.copyOf(values);
    }

    /**
     * 读取必填的路径参数。
     *
     * @param parameters 参数映射
     * @param key        参数键
     * @return 路径
     * @throws IllegalStateException 参数缺失时抛出
     */
    private static Path requiredPath(Map<String, String> parameters, String key) {
        return Path.of(required(parameters, key));
    }

    /**
     * 读取整型参数。
     *
     * @param parameters 参数映射
     * @param key        参数键
     * @param fallback   缺省值
     * @return 参数值
     * @throws IllegalStateException 参数不是合法整数时抛出
     */
    private static int intParameter(Map<String, String> parameters, String key, int fallback) {
        String value = parameters == null ? null : parameters.get(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalStateException("端口实现参数不是合法整数: " + key + "=" + value,
                    exception);
        }
    }

    /**
     * 构造嵌入策略 —— 无外部依赖的词形计数袋。
     *
     * <p><b>为什么不用「外部嵌入服务」作为默认</b>：
     * 平台默认装配必须能在<b>没有任何外部服务</b>的情况下跑起来 ——
     * 那是「本地开发与单元测试」的基本要求。
     * 真接入外部嵌入模型时，由部署侧提供自己的 {@code EmbeddingStrategy} Bean。
     *
     * @param parameters 参数映射
     * @return 嵌入策略
     */
    private static EmbeddingStrategy embeddingStrategyOf(Map<String, String> parameters) {
        return new LexicalBagEmbeddingStrategy(
                intParameter(parameters, PARAM_EMBEDDING_DIMENSION, DEFAULT_EMBEDDING_DIMENSION));
    }

    /**
     * 构造 JDBC 连接提供者。
     *
     * <p><b>为什么直接用 lambda 而不是复用某个具名接口</b>：
     * pgvector 的检索实现与记忆实现各自定义了形态完全相同的连接供给接口
     * （都是「给我一个连接，调用方负责关闭」），
     * 但它们是<b>两个互不相关的类型</b>。
     * lambda 的目标类型由接收方决定 ——
     * 同一个 lambda 表达式可以适配到其中任意一个，
     * 无需在两处具名类型之间做转换。
     *
     * @param parameters 参数映射
     * @return 连接供给逻辑
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorLongTermStore.ConnectionProvider longTermConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造 pgvector 检索用的连接提供者。
     *
     * @param parameters 参数映射
     * @return 连接提供者
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorRetrieverAdapter.ConnectionProvider retrieverConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造 pgvector 索引用的连接提供者。
     *
     * <p><b>为什么与检索侧分开而不复用</b>：
     * 两者的连接供给接口是<b>两个互不相关的类型</b>
     * （{@code PgVectorRetrieverAdapter.ConnectionProvider} 与
     * {@code PgVectorIndexerAdapter.ConnectionProvider}），
     * 它们各自定义在各自的实现类里 ——
     * 强行统一成一个共享接口，会让「索引与检索是两个端口」
     * 这件事在类型上不再可见。
     *
     * @param parameters 参数映射
     * @return 连接提供者
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorIndexerAdapter.ConnectionProvider indexerConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造 pgvector 心智状态用的连接提供者。
     *
     * <p><b>为什么与检索侧、索引侧分开而不复用</b>：
     * 三个连接供给接口是<b>三个互不相关的类型</b>，
     * 各自定义在各自的实现类里 ——
     * 强行统一成一个共享接口，会让「心智状态、检索、索引是三个不同的存储职责」
     * 这件事在类型上不再可见。
     *
     * @param parameters 部署参数
     * @return 连接提供者
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorMindStateAdapter.ConnectionProvider mindStateConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造执行单元用的连接提供者。
     *
     * <p><b>为什么单独一个方法而不是复用心智状态的</b>：
     * 执行事实与心智状态是两个限界上下文，它们的存储可以部署在不同的库上
     * （心智状态需要 pgvector，执行事实只需要普通 PostgreSQL）。
     * 共用一个连接串会把「它们可以分开」这件事在结构上抹掉。
     *
     * @param parameters 部署参数
     * @return 连接提供者
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorLongTermStore.ConnectionProvider executionConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造 pgvector 溯源用的连接提供者。
     *
     * <p><b>为什么与心智状态侧分开而不复用</b>：
     * 同上 —— 两个连接供给接口是两个互不相关的类型，
     * 各自定义在各自的实现类里。
     *
     * @param parameters 部署参数
     * @return 连接提供者
     * @throws IllegalStateException 连接串缺失时抛出
     */
    private static PgVectorProvenanceAdapter.ConnectionProvider provenanceConnectionProvider(
            Map<String, String> parameters) {
        String url = required(parameters, PARAM_JDBC_URL);
        String username = parameters.getOrDefault(PARAM_JDBC_USERNAME, "");
        String password = parameters.getOrDefault(PARAM_JDBC_PASSWORD, "");
        return () -> java.sql.DriverManager.getConnection(url, username, password);
    }

    /**
     * 构造意图推理用的模型提供方。
     *
     * <p><b>为什么这里直接构造 HTTP 模型提供方而不是解析模型端口</b>：
     * 端口清单负责「有哪些候选实现」，
     * 而<b>跨端口的组合</b>（意图推理要用模型端口选中的那个实现）
     * 属于装配期接线，由能力层的绑定器完成。
     * 清单层若也去解析模型端口，就会出现<b>两个地方各自决定模型实现</b>的分裂 ——
     * 而「这次推理用哪个模型」必须只有一个答案。
     * <p>
     * 因此这里按同一套部署参数构造一个 HTTP 模型提供方，
     * 让意图推理与模型端口<b>用同一组 endpoint / api-key</b> ——
     * 配置写一次，两处生效。
     *
     * @param parameters 部署参数
     * @return 模型提供方
     * @throws IllegalStateException 模型服务地址缺失时抛出
     */
    private static ModelProviderPort modelProviderOf(Map<String, String> parameters) {
        return new HttpModelProvider(
                required(parameters, PARAM_ENDPOINT),
                parameters.getOrDefault(PARAM_API_KEY, ""));
    }
}
