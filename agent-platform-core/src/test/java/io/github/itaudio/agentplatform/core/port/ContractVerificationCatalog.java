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
import io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.http.HttpRetrievalAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0SemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.memory.InMemorySemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorSemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus;
import io.github.itaudio.agentplatform.adapter.message.kafka.KafkaMessageBus;
import io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus;
import io.github.itaudio.agentplatform.adapter.message.rocketmq.RocketMqMessageBus;
import io.github.itaudio.agentplatform.adapter.metrics.http.PrometheusMetricsSourceAdapter;
import io.github.itaudio.agentplatform.adapter.metrics.local.LocalMetricsSourceAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.FallbackIntentReasoningAdapter;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.execution.postgres.PostgresExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.intent.LlmIntentReasoningAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter;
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
import java.util.List;

/**
 * 契约验证登记清单 —— 平台侧「端口 → 已验证实现」的权威映射。
 *
 * <p><b>为什么把清单集中在一处而不是散在各契约测试类里</b>：
 * 门禁要回答的是「某端口的实现是否都验证过」。
 * 若清单散落在十三个测试类里，要回答「某个端口的全部实现是否验证过」
 * 就得翻遍所有测试类 —— 而那正是这道门禁本该让人不必做的事。
 * 集中一处后，门禁的核对逻辑是 O(1) 的查表。
 *
 * <p><b>为什么实现标识来自实现类常量</b>：
 * 写字面量就有「拼错了但没人发现」的可能 ——
 * 而门禁登记错了标识，等于给那个实现开了后门。
 * 从实现类取常量，标识只有一个出处。
 *
 * <p><b>本清单与各契约测试类的登记互为校验</b>：
 * 契约测试类在自己跑完后登记实际验证过的实现；
 * 本清单声明「应该」被验证的实现。
 * 两者不一致，说明有实现漏跑了契约测试 —— 由
 * {@link #verifyConsistency()} 在测试中核对。
 *
 * <p><b>为什么 pgvector 检索实现在清单里</b>：
 * 它在 {@code PgVectorRetrieverAdapterIntegrationTest} 里
 * 跑的是<b>同一组</b> {@link io.github.itaudio.agentplatform.adapter.contract.KnowledgeRetrieverContract} 断言
 * —— 与其它实现走的是同一个契约，只是数据准备需要真实 pgvector 环境，
 * 因此落在集成测试类里而不是契约测试运行器里。
 * 「通过了契约断言」是唯一标准，「在哪个测试类里跑的」不是。
 */
public final class ContractVerificationCatalog {

    /** 端口标识 → 该端口已通过契约测试的实现标识清单。 */
    private static final java.util.Map<String, List<String>> VERIFIED = java.util.Map.ofEntries(
            java.util.Map.entry("config.source", List.of(
                    FileConfigAdapter.IMPLEMENTATION_ID,
                    HttpConfigSourceAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("config.registry", List.of(
                    LocalRegistryAdapter.IMPLEMENTATION_ID,
                    HttpRegistryAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("config.mcp-registry", List.of(
                    LocalMcpRegistryAdapter.IMPLEMENTATION_ID,
                    HttpMcpRegistryAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("intent.resolver", List.of(
                    RuleTableIntentResolver.IMPLEMENTATION_ID,
                    FallbackIntentResolver.IMPLEMENTATION_ID)),
            java.util.Map.entry("message.bus", List.of(
                    InMemoryMessageBus.IMPLEMENTATION_ID,
                    FileMessageBus.IMPLEMENTATION_ID,
                    KafkaMessageBus.IMPLEMENTATION_ID,
                    RocketMqMessageBus.IMPLEMENTATION_ID)),
            java.util.Map.entry("orchestration.subagent", List.of(
                    InProcessSubAgentExecutor.IMPLEMENTATION_ID,
                    FallbackSubAgentExecutor.IMPLEMENTATION_ID)),
            java.util.Map.entry("orchestration.skill", List.of(
                    InMemorySkillExecutionAdapter.IMPLEMENTATION_ID,
                    FallbackSkillExecutionAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("orchestration.mcp", List.of(
                    McpToolInvokerAdapter.IMPLEMENTATION_ID,
                    FallbackMcpToolInvoker.IMPLEMENTATION_ID)),
            java.util.Map.entry("model.provider", List.of(
                    HttpModelProvider.IMPLEMENTATION_ID,
                    FixedResponseModelProvider.IMPLEMENTATION_ID)),
            java.util.Map.entry("knowledge.retriever", List.of(
                    InMemoryRetrieverAdapter.IMPLEMENTATION_ID,
                    LocalLexicalRetrieverAdapter.IMPLEMENTATION_ID,
                    HttpRetrievalAdapter.IMPLEMENTATION_ID,
                    ChromaRetrieverAdapter.IMPLEMENTATION_ID,
                    PgVectorRetrieverAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("knowledge.indexer", List.of(
                    InMemoryIndexerAdapter.IMPLEMENTATION_ID,
                    PgVectorIndexerAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.semantic", List.of(
                    InMemorySemanticMemoryAdapter.IMPLEMENTATION_ID,
                    Mem0SemanticMemoryAdapter.IMPLEMENTATION_ID,
                    PgVectorSemanticMemoryAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.mindstate", List.of(
                    InMemoryMindStateAdapter.IMPLEMENTATION_ID,
                    PgVectorMindStateAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.provenance", List.of(
                    InMemoryProvenanceAdapter.IMPLEMENTATION_ID,
                    PgVectorProvenanceAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("memory.intent", List.of(
                    LlmIntentReasoningAdapter.IMPLEMENTATION_ID,
                    FallbackIntentReasoningAdapter.IMPLEMENTATION_ID)),
            // 执行单元：内存实现已跑通契约；PostgreSQL 实现在 Docker 可用时跑同一组断言。
            java.util.Map.entry("execution.unit", List.of(
                    InMemoryExecutionUnitAdapter.IMPLEMENTATION_ID,
                    PostgresExecutionUnitAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("eval.dataset", List.of(
                    LocalEvalDatasetAdapter.IMPLEMENTATION_ID,
                    FileEvalDatasetAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("eval.judge", List.of(
                    RuleEvalJudgeAdapter.IMPLEMENTATION_ID,
                    HttpEvalJudgeAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("security.threat", List.of(
                    LocalThreatScannerAdapter.IMPLEMENTATION_ID,
                    HttpThreatScannerAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("audit.sink", List.of(
                    LocalAuditSinkAdapter.IMPLEMENTATION_ID,
                    FileAuditSinkAdapter.IMPLEMENTATION_ID)),
            java.util.Map.entry("metrics.source", List.of(
                    LocalMetricsSourceAdapter.IMPLEMENTATION_ID,
                    PrometheusMetricsSourceAdapter.IMPLEMENTATION_ID)));

    private ContractVerificationCatalog() {
    }

    /**
     * 取全部「端口 → 已验证实现」的映射。
     *
     * @return 映射
     */
    public static java.util.Map<String, List<String>> verified() {
        return VERIFIED;
    }

    /**
     * 取某端口已验证的实现标识清单。
     *
     * @param portId 端口标识
     * @return 实现标识清单；该端口无登记时返回空列表
     */
    public static List<String> verifiedOf(String portId) {
        return VERIFIED.getOrDefault(portId, List.of());
    }

    /**
     * 把清单登记到门禁。
     *
     * @param gate 门禁
     */
    public static void registerInto(PortContractGate gate) {
        VERIFIED.forEach((portId, implementationIds) -> {
            for (String implementationId : implementationIds) {
                gate.markVerified(portId, implementationId);
            }
        });
    }

    /**
     * 核对「清单声明」与「契约测试实际登记」是否一致。
     *
     * <p><b>为什么要核对双向</b>：
     * 只核对「清单里的都登记了」，会漏掉「登记了但清单里没有的」——
     * 后者意味着某个实现跑了契约测试却不在权威清单里，
     * 门禁就管不到它。两边都查，才能保证清单是权威的。
     *
     * @param actualRegistered 契约测试实际登记的实现标识集合
     * @return 不一致的实现标识清单；一致时返回空列表
     */
    public static List<String> verifyConsistency(java.util.Set<String> actualRegistered) {
        java.util.Set<String> declared = new java.util.LinkedHashSet<>();
        VERIFIED.values().forEach(declared::addAll);

        List<String> inconsistent = new java.util.ArrayList<>();
        for (String implementationId : declared) {
            if (!actualRegistered.contains(implementationId)) {
                inconsistent.add("清单声明但未登记: " + implementationId);
            }
        }
        for (String implementationId : actualRegistered) {
            if (!declared.contains(implementationId)) {
                inconsistent.add("已登记但清单未声明: " + implementationId);
            }
        }
        return List.copyOf(inconsistent);
    }
}
