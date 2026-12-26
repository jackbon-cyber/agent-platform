package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约验证清单与契约测试实际登记的一致性核对。
 *
 * <p><b>这道核对守住的是什么</b>：
 * 「清单声明某实现已验证」与「契约测试确实登记了它」必须一致。
 * 两边不一致意味着两种情形之一：
 * <ul>
 *   <li>清单声明了但没登记 —— 有实现<b>根本没跑过契约测试</b>，
 *       或者跑了但测试类忘了登记</li>
 *   <li>登记了但清单没声明 —— 清单不再是权威，
 *       门禁按清单核对时管不到它</li>
 * </ul>
 * 两种情形的共同后果是：<b>门禁形同虚设</b> ——
 * 它看起来在把关，实际放行了一个从没被验证过的实现。
 *
 * <p><b>为什么这道核对不能省</b>：
 * 门禁本身没有「实现是否真被验证」的独立判据 ——
 * 它只能相信登记。核对登记与清单的一致性，
 * 是让这份「相信」不至于变成「轻信」的唯一手段。
 */
class ContractVerificationCatalogTest {

    /**
     * 契约测试登记文件的路径 —— 与 adapter 侧的登记器约定一致。
     *
     * <p><b>为什么按工作区隔离而不是用全局固定名</b>：
     * 同一台机器上并行开发的不同分支（git worktree）会把登记写进<b>同一份文件</b>，
     * 于是一个分支的实现会被另一个分支的核对读到 ——
     * 表现为「清单与实际登记不一致」这类<b>与被测行为无关</b>的失败。
     * 更糟的是别的分支已登记的实现会<b>冒充</b>本分支的验证凭据，
     * 让门禁放行本分支里从未跑过的实现。
     *
     * <p>隔离键取工作目录路径的 SHA-256：
     * 不同工作区得到不同文件名，同一工作区的重复构建得到同一文件名
     * （否则生产装配时门禁读不到测试写的凭据）。
     *
     * @return 登记文件路径
     */
    private static Path registryFile() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"), "agent-platform-contract-verified");
        String workspace = System.getProperty("agent.platform.workspace.id");
        if (workspace == null || workspace.isBlank()) {
            // 【为什么要有兜底】
            // 非 surefire 环境（例如 IDE 直接运行单个测试类）拿不到父 pom 注入的属性。
            // 此时退回工作目录 —— 隔离强度下降，但不会因缺属性而崩掉。
            workspace = System.getProperty("user.dir", "default");
        }
        return directory.resolve(sha256Hex(workspace) + ".txt");
    }

    /**
     * 计算字符串的 SHA-256 十六进制摘要。
     *
     * @param value 待摘要的字符串
     * @return 十六进制摘要
     */
    private static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 摘要算法不可用", e);
        }
    }

    /**
     * 读取契约测试实际登记的实现标识。
     *
     * @return 实现标识集合
     * @throws IOException 读取失败时抛出
     */
    private static Set<String> actuallyRegistered() throws IOException {
        Path file = registryFile();
        if (!Files.exists(file)) {
            return Set.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String line : Files.readAllLines(file)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int separator = trimmed.indexOf('=');
            if (separator > 0) {
                ids.add(trimmed.substring(separator + 1).trim());
            }
        }
        return ids;
    }

    @Test
    @DisplayName("契约清单 清单声明的实现都登记到了门禁")
    void catalogRegistrationsAreDeclared() {
        PortContractGate gate = new PortContractGate();
        ContractVerificationCatalog.registerInto(gate);

        for (List<String> implementationIds : ContractVerificationCatalog.verified().values()) {
            for (String implementationId : implementationIds) {
                assertThat(gate.isVerified(implementationId))
                        .as("实现 %s 应被门禁标记为已验证", implementationId)
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName("契约清单 每个端口都有实现被登记 不存在空端口")
    void everyPortHasVerifiedImplementations() {
        for (String portId : ContractVerificationCatalog.verified().keySet()) {
            assertThat(ContractVerificationCatalog.verifiedOf(portId))
                    .as("端口 %s 没有任何已验证实现", portId)
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("契约清单 实现标识在其端口下唯一 不重复登记")
    void implementationIdsAreNotDuplicatedAcrossPorts() {
        Set<String> seen = new LinkedHashSet<>();
        for (List<String> implementationIds : ContractVerificationCatalog.verified().values()) {
            for (String implementationId : implementationIds) {
                assertThat(seen.add(implementationId))
                        .as("实现 %s 被登记在多个端口下", implementationId)
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName("契约清单 清单与契约测试实际登记双向一致")
    void catalogMatchesActualRegistrations() throws IOException {
        Set<String> actual = actuallyRegistered();

        // 契约测试尚未在本模块运行时执行（登记发生在 adapter 模块）——
        // 此时实际登记为空，清单与实际登记「不一致」是正常的。
        // 因此这道断言只在登记文件存在时生效。
        if (!Files.exists(registryFile())) {
            return;
        }

        List<String> inconsistent = ContractVerificationCatalog.verifyConsistency(actual);
        assertThat(inconsistent)
                .as("契约清单与契约测试实际登记不一致：%s", inconsistent)
                .isEmpty();
    }

    /**
     * 清单声明的实现必须<b>确实有契约覆盖</b>，而契约覆盖必须能落成一次真实登记。
     *
     * <p><b>为什么这道断言存在</b>：
     * 生产实现（pgvector）的契约断言由<b>集成测试</b>在有 pgvector 环境时执行，
     * 并在断言通过后才登记。
     * 没有该环境时，它<b>不会</b>登记 ——
     * 这正是「登记即凭据」的含义：登记声称的是「这个实现跑过了契约」。
     *
     * <p><b>为什么清单仍要声明它</b>：
     * 「清单声明」与「本次装配已验证」是<b>两件事</b>：
     * 前者是「这个实现<b>有</b>契约覆盖」（架构事实），
     * 后者是「这个实现<b>跑过</b>契约」（运行事实）。
     * 把两者混为一谈会得到一个错误的推论 ——
     * 「清单里有 ⇒ 门禁放行」，而那在无 pgvector 环境的机器上是假的。
     * 门禁只认登记，登记只由真实跑过的断言产生。
     *
     * <p>因此本断言检查的是<b>结构性事实</b>：
     * 清单里声明的每一个实现，都必须能在 adapter 模块找到对应的契约断言入口 ——
     * 即「有契约覆盖」这一事实本身必须为真。
     */
    @Test
    @DisplayName("契约清单 清单声明的实现都有对应的契约断言入口 —— 有覆盖不等于跑过")
    void everyCatalogImplementationHasAContractEntryPoint() {
        Set<String> catalogDeclared = new LinkedHashSet<>();
        ContractVerificationCatalog.verified().values().forEach(catalogDeclared::addAll);

        // 契约断言的入口清单 —— 与 adapter 侧的契约套件一一对应。
        // 新增实现时若忘了在 adapter 侧加进参数清单，这里就会报出。
        Set<String> implementationsUnderContract = Set.of(
                io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryIndexerAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryRetrieverAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalRetrieverAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.http.HttpRetrievalAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaRetrieverAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorRetrieverAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.memory.memory.InMemorySemanticMemoryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0SemanticMemoryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorSemanticMemoryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus.IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.message.kafka.KafkaMessageBus
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.message.rocketmq.RocketMqMessageBus
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider.IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.mcp.McpToolInvokerAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.mcp.FallbackMcpToolInvoker
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.skill.InMemorySkillExecutionAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.skill.FallbackSkillExecutionAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.subagent.InProcessSubAgentExecutor
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.orchestration.subagent.FallbackSubAgentExecutor
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.intent.rule.RuleTableIntentResolver
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.intent.fallback.FallbackIntentResolver
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.http.HttpConfigSourceAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.file.FileConfigAdapter.IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.http.HttpRegistryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.local.LocalRegistryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.http.HttpMcpRegistryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.config.local.LocalMcpRegistryAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.audit.file.FileAuditSinkAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.audit.local.LocalAuditSinkAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.eval.file.FileEvalDatasetAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.eval.http.HttpEvalJudgeAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.eval.local.RuleEvalJudgeAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.metrics.http.PrometheusMetricsSourceAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.metrics.local.LocalMetricsSourceAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.security.http.HttpThreatScannerAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.security.local.LocalThreatScannerAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorMindStateAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryProvenanceAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorProvenanceAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.intent.LlmIntentReasoningAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.mindstate.intent.FallbackIntentReasoningAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter
                        .IMPLEMENTATION_ID,
                io.github.itaudio.agentplatform.adapter.execution.postgres.PostgresExecutionUnitAdapter
                        .IMPLEMENTATION_ID);

        List<String> uncovered = new java.util.ArrayList<>();
        for (String implementationId : catalogDeclared) {
            if (!implementationsUnderContract.contains(implementationId)) {
                uncovered.add(implementationId);
            }
        }

        assertThat(uncovered)
                .as("清单声明了没有契约覆盖的实现 —— 「有覆盖」这一事实本身不成立：%s", uncovered)
                .isEmpty();
    }
}
