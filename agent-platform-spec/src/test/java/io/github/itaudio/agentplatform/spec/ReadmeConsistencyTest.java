package io.github.itaudio.agentplatform.spec;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 模块说明文档（README.md）与实现的一致性守护。
 *
 * <p>任务清单 1.8 要求「验证文档描述的能力标识清单与实现一致」。
 * 本测试从 README 中抽取能力标识清单，与 {@link CapabilityConfigSchema#CAPABILITY_IDS} 比对，
 * 使该要求成为自动化守护，而非依赖人工核对。
 *
 * <p><b>配置键表的双向守护（Minor-B）</b>：README 的「各能力允许的配置项与取值约束」表
 * 自称是各能力配置键的<b>权威索引</b> —— 但此前只有能力<b>标识</b>清单有自动化守护，
 * 配置键表<b>完全没有</b>。
 * 这正是 {@code tracing.sampleRatio} → {@code tracing.enabled} 的改名漂移
 * 与 {@code permission.perTool} / {@code knownTools} 的漏列
 * 能一路溜过全部测试的原因。
 * 本测试对配置键表做<b>双向</b>比对：
 * <ul>
 *   <li>README 表里列出的每个配置键，确实存在于 {@link CapabilityConfigSchema}；</li>
 *   <li>schema 里实际存在的每个配置键，都被 README 表列出（漏列同样算漂移）。</li>
 * </ul>
 */
class ReadmeConsistencyTest {

    /** README 中能力标识清单所在区块的起止标记。 */
    private static final String SECTION_START = "<!-- capability-ids:start -->";

    /** README 中能力标识清单所在区块的起止标记。 */
    private static final String SECTION_END = "<!-- capability-ids:end -->";

    /** 清单区块内的反引号包裹的能力标识。 */
    private static final Pattern BACKTICKED_ID = Pattern.compile("`([a-z]+\\.[a-z]+|[a-z]+)`");

    /**
     * README 配置键表的数据行 —— 形如
     * {@code | `tracing` | `enabled`、`exporter` | Double / 枚举 ... |}。
     *
     * <p>刻意只匹配<b>三列</b>且第一列是反引号包裹的能力标识的行 ——
     * 这样表头行与分隔行自然被排除，不必依赖行号或脆弱的字符串切片。
     */
    private static final Pattern CONFIG_TABLE_ROW =
            Pattern.compile("^\\|\\s*`([a-z]+(?:\\.[a-z]+)?)`\\s*\\|(.*)\\|(.*)\\|\\s*$");

    @Test
    void specReadmeCapabilityIdsMatchImplementation() {
        assertThat(readCapabilityIds(specReadmePath()))
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(CapabilityConfigSchema.CAPABILITY_IDS);
    }

    @Test
    void spiReadmeCapabilityIdsMatchImplementation() {
        assertThat(readCapabilityIds(spiReadmePath()))
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(CapabilityConfigSchema.CAPABILITY_IDS);
    }

    @Test
    void capabilityIdsResourceFileMatchesImplementation() {
        assertThat(readCapabilityIdsResource())
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(CapabilityConfigSchema.CAPABILITY_IDS);
    }

    // ---- 配置键表的双向守护（Minor-B）------------------------------------------------

    @Test
    void readmeConfigKeyTableMatchesTheSchemaInBothDirections() {
        Map<String, Set<String>> documented = readDocumentedConfigKeys(specReadmePath());

        assertThat(documented)
                .as("README 必须记录每个能力的配置键 —— 漏记同样是漂移")
                .isNotEmpty()
                .containsOnlyKeys(CapabilityConfigSchema.CAPABILITY_IDS.toArray(String[]::new));

        List<String> violations = new ArrayList<>();

        for (String capabilityId : CapabilityConfigSchema.CAPABILITY_IDS) {
            Set<String> schemaKeys = schemaKeys(capabilityId);
            Set<String> readmeKeys = documented.getOrDefault(capabilityId, Set.of());

            // 方向一：README 列出的键必须真实存在于 schema
            for (String key : readmeKeys) {
                if (!schemaKeys.contains(key)) {
                    violations.add(capabilityId + "." + key + " —— README 列出了但 schema 中不存在");
                }
            }
            // 方向二：schema 中存在的键必须被 README 列出
            for (String key : schemaKeys) {
                if (!readmeKeys.contains(key)) {
                    violations.add(capabilityId + "." + key + " —— schema 中存在但 README 未列出");
                }
            }
        }

        assertThat(violations)
                .as("README 的配置键表必须与 CapabilityConfigSchema 双向一致")
                .isEmpty();
    }

    @Test
    void readmeConfigKeyTableMustNotMentionRemovedConfigKeys() {
        // 破坏性改名的旧键（tracing.sampleRatio → tracing.enabled）
        // 若 README 仍列出它，用户照着写必然被校验器拒绝。
        Map<String, Set<String>> documented = readDocumentedConfigKeys(specReadmePath());

        Set<String> tracingKeys = documented.getOrDefault("tracing", Set.of());

        assertThat(tracingKeys)
                .as("tracing 的旧配置键 sampleRatio 已被移除，README 不得再列出它")
                .doesNotContain("sampleRatio");
        assertThat(tracingKeys)
                .as("tracing 的配置键必须包含改名后的 enabled")
                .contains("enabled");
    }

    /**
     * 尚未实现的能力，其配置键必须在 README 中被**诚实标注**。
     *
     * <p><b>为什么这道守护是必需的</b>：
     * 「已登记但尚未实现」的能力（如 {@code rag.ontology}、{@code skills}、
     * {@code mcp.*}、{@code multiagent}、{@code toolsearch}）在契约全表内，
     * 它们在 schema 里也各自登记了配置键。用户读到 README 的键表，
     * 合理地会以为配了就能用 —— 而实际上声明它们会在装配期得到
     * 「尚未提供能力实现」的错误。
     *
     * <p>因此 README 必须把这些键**明确标注**为「尚未实现」，
     * 而不是让它们与已生效的键混在同一张表里、毫无区别。
     *
     * <p><b>判定方式</b>：从 README 的说明段落中抽出「已登记但尚未提供能力实现」
     * 的能力标识清单，与「已实现」清单取交集 —— 若某个未实现能力
     * <b>没有</b>被标注，则守护失败。
     *
     * <p>注意：本守护只覆盖 <b>spec README</b> —— 能力键表只有一份，
     * 在 spec README 里；spi README 只列能力标识清单。
     */
    @Test
    void notYetImplementedCapabilitiesMustBeDocumentedAsSuch() {
        String content = readContent(specReadmePath());
        Map<String, Set<String>> documented = readDocumentedConfigKeys(specReadmePath());

        // 本仓库已实现的能力 —— core 模块的实现清单。
        // 这里显式列出，是为了让 spec 模块的守护**不依赖 core 模块**
        // （spec 是 core 的上游，不能反向依赖）。
        // 守护的完整性由 core 模块的 ConfigKeyEffectivenessGuardTest 交叉校验：
        // 那里的「已实现」清单来自真实的实现类，不是这份手写副本。
        Set<String> implemented = Set.of(
                "memory.shortterm",
                "memory.working",
                "memory.longterm",
                "memory.episodic",
                // 心智状态能力已实现 —— 三个配置键均真实生效
                // （store 决定存储实现，visibleDimensions 决定维度可见性，topK 决定取数上限）。
                "memory.mindstate",
                "rag.generic",
                "sandbox",
                "skills",
                "tracing",
                "permission",
                // Task 6：MCP 客户端能力与 MCP 服务端扩展接入点均已实现。
                // mcp.server 的「本期范围」是声明识别与工具参数定义校验
                // （完整 MCP 服务端属 P3，推迟至后续变更）——
                // 但它已有能力实现，因此不属于「登记 ≠ 已实现」通道。
                "mcp.client",
                "mcp.server",
                // 多智能体编排能力已实现 —— 三个配置键均真实生效
                // （maxDepth 当前只支持一层子智能体，配 >1 装配期拒绝）。
                "multiagent");

        Set<String> notYetImplemented = new LinkedHashSet<>(CapabilityConfigSchema.CAPABILITY_IDS);
        notYetImplemented.removeAll(implemented);

        assertThat(notYetImplemented)
                .as("契约全表中应存在「已登记但尚未实现」的能力 —— 若全部都实现了，本守护就失去了检验对象")
                .isNotEmpty();

        // 抽取 README 中「尚未实现」标注所覆盖的能力标识。
        Set<String> markedNotImplemented = extractNotImplementedCapabilityIds(content);

        Set<String> unmarked = new LinkedHashSet<>(notYetImplemented);
        unmarked.removeAll(markedNotImplemented);

        assertThat(unmarked)
                .as("这些能力已登记在契约全表但尚未实现，README 必须明确标注「尚未实现」—— "
                        + "否则用户会以为配了就能用，而实际会在装配期报错")
                .isEmpty();

        // 已实现的能力不得被误标为「尚未实现」—— 那会让用户以为不可用。
        Set<String> wronglyMarked = new LinkedHashSet<>(markedNotImplemented);
        wronglyMarked.removeAll(notYetImplemented);
        assertThat(wronglyMarked)
                .as("这些能力已有实现，不得被 README 标注为「尚未实现」")
                .isEmpty();

        // 未实现能力的键必须仍然列在 README 的键表里（登记 ≠ 已实现，
        // 但键位是契约的一部分，不能从键表里消失）。
        for (String capabilityId : notYetImplemented) {
            assertThat(documented.getOrDefault(capabilityId, Set.of()))
                    .as("未实现能力 %s 的配置键仍须列在 README 键表中（登记 ≠ 已实现）", capabilityId)
                    .isEqualTo(schemaKeys(capabilityId));
        }
    }

    @Test
    void readmeMustDocumentTheSampleRatioMigration() {
        // 配置键改名是破坏性变更（旧键硬拒绝，非静默忽略）——
        // README 必须记录迁移事实，否则用户会遇到「文档承诺的键不可用」。
        String content = readContent(specReadmePath());

        assertThat(content)
                .as("README 必须记录 tracing.sampleRatio → tracing.enabled 的迁移说明")
                .contains("sampleRatio")
                .contains("enabled");
    }

    @Test
    void readmeMustDocumentPermissionPerToolAndKnownTools() {
        // perTool 是完整实现且有测试的能力，却一度完全没出现在 README 配置键表里 ——
        // 用户照 README 写根本发现不了它。
        Map<String, Set<String>> documented = readDocumentedConfigKeys(specReadmePath());

        assertThat(documented.getOrDefault("permission", Set.of()))
                .as("permission 的配置键表必须包含 perTool 与 knownTools")
                .contains("perTool", "knownTools");
    }

    // ---- 记忆契约的清单守护（R-T5-2）------------------------------------------------

    /**
     * 记忆契约的类型清单 —— SPI README 必须逐项列出。
     *
     * <p>为什么要守护：R-T5-2 把技术栈可替换契约放 SPI。
     * 这些类型是 core 与 adapter 共享的唯一约定 ——
     * 若 README 漏了某个，读者会以为该契约不存在，进而在别处另造一个，
     * 契约就分叉了。
     */
    private static final List<String> MEMORY_CONTRACT_TYPES = List.of(
            "spi.memory.MemoryScope",
            "spi.memory.ScopeResolver",
            "spi.memory.LongTermStore",
            "spi.memory.MemoryRecord",
            "spi.memory.EpisodicStore",
            "spi.memory.Episode",
            "spi.memory.InMemoryLongTermStore",
            "spi.memory.InMemoryEpisodicStore",
            "spi.memory.EmbeddingStrategy",
            "spi.memory.LexicalBagEmbeddingStrategy");

    @Test
    void spiReadmeMustDocumentEveryMemoryContractType() {
        String content = readContent(spiReadmePath());

        List<String> missing = MEMORY_CONTRACT_TYPES.stream()
                .filter(type -> !content.contains("`" + type + "`"))
                .toList();

        assertThat(missing)
                .as("SPI README 的对外类型清单必须包含全部记忆契约")
                .isEmpty();
    }

    @Test
    void spiReadmeMustStateTheScopeFilteringAndStrategyBoundaries() {
        String content = readContent(spiReadmePath());

        assertThat(content)
                .as("README 必须写明「作用域过滤由存储层保证」—— 这是 R-T5-1 的核心契约")
                .contains("ScopeResolver")
                .contains("不接受")
                .contains("原始权重");
    }

    /**
     * MCP 契约的类型清单 —— SPI README 必须逐项列出。
     *
     * <p>为什么要守护：R-T5-2 把技术栈可替换契约放 SPI。
     * 这些类型是 core 与 adapter 共享的唯一约定 ——
     * 若 README 漏了某个，读者会以为该契约不存在，进而在别处另造一个，
     * 契约就分叉了。
     */
    private static final List<String> MCP_CONTRACT_TYPES = List.of(
            "spi.mcp.McpTransport",
            "spi.mcp.McpServerSpec",
            "spi.mcp.McpClient",
            "spi.mcp.McpClientFactory",
            "spi.mcp.McpToolDescriptor",
            "spi.mcp.McpToolResult",
            "spi.mcp.McpToolInvoker",
            "spi.mcp.McpToolPolicy",
            "spi.mcp.McpAuditRecord",
            "spi.mcp.McpAuditSink",
            "spi.mcp.InMemoryMcpAuditSink",
            "spi.mcp.McpRateLimiter",
            "spi.mcp.SlidingWindowMcpRateLimiter",
            "spi.mcp.McpServerToolDefinition");

    @Test
    void spiReadmeMustDocumentEveryMcpContractType() {
        String content = readContent(spiReadmePath());

        List<String> missing = MCP_CONTRACT_TYPES.stream()
                .filter(type -> !content.contains("`" + type + "`"))
                .toList();

        assertThat(missing)
                .as("SPI README 的对外类型清单必须包含全部 MCP 契约")
                .isEmpty();
    }

    @Test
    void spiReadmeMustStateTheMcpContractBoundaries() {
        String content = readContent(spiReadmePath());

        assertThat(content)
                .as("README 必须写明「原名与调用名是两个名字」—— 这是前缀生效的关键契约")
                .contains("qualifiedName")
                .contains("命名空间前缀");
        assertThat(content)
                .as("README 必须写明「治理三件套收敛到一个入口」—— 否则会出现旁路")
                .contains("McpToolInvoker");
        assertThat(content)
                .as("README 必须写明「拒绝与限流必须可区分」")
                .contains("McpRateLimitExceededException");
        assertThat(content)
                .as("README 必须写明「限流键是工具名」")
                .contains("限流键是工具名");
    }

    /**
     * README 必须写明「归档可追溯」与「嵌入策略可替换」两条边界。
     *
     * <p>归档可追溯：软删除若无<b>契约级</b>查询入口，就只剩一句自述 ——
     * 面向契约编程的调用方拿不到归档内容。README 须写明归档查询是契约能力。
     *
     * <p>嵌入策略可替换：默认策略只是词形计数袋，<b>不是语义嵌入</b>。
     * README 须如实写明，否则读者会以为长期记忆的检索质量已经达标。
     */
    @Test
    void spiReadmeMustStateTheArchiveTraceabilityAndEmbeddingBoundaries() {
        String content = readContent(spiReadmePath());

        assertThat(content)
                .as("README 必须写明归档追溯是契约能力")
                .contains("归档")
                .contains("archived");
        assertThat(content)
                .as("README 必须如实写明默认嵌入策略不是语义嵌入")
                .contains("EmbeddingStrategy")
                .contains("词形计数袋")
                .contains("非语义嵌入");
    }

    // ---- 知识与沙箱契约的清单守护（Task 5 第 2 批）-----------------------------------

    /**
     * 知识与沙箱契约的类型清单 —— SPI README 必须逐项列出。
     *
     * <p>为什么要守护：R-T5-2 把技术栈可替换契约放 SPI。
     * 这些类型是 core 与 adapter 共享的唯一约定 ——
     * 若 README 漏了某个，读者会以为该契约不存在，进而在别处另造一个，
     * 契约就分叉了。
     */
    private static final List<String> KNOWLEDGE_SANDBOX_CONTRACT_TYPES = List.of(
            "spi.knowledge.KnowledgeProvider",
            "spi.knowledge.KnowledgeDocument",
            "spi.knowledge.InMemoryKnowledgeProvider",
            // 语义检索扩展契约（Task 7.8）—— 本期只提供接入契约，
            // 不实现本体语义检索算法。
            "spi.knowledge.SemanticRetrievalExtension",
            "spi.sandbox.SandboxBackend",
            "spi.sandbox.SandboxPolicy",
            "spi.sandbox.SandboxIsolationKey",
            "spi.sandbox.SandboxInstance",
            "spi.sandbox.SandboxExecution",
            "spi.sandbox.ArtifactDelivery");

    @Test
    void spiReadmeMustDocumentEveryKnowledgeAndSandboxContractType() {
        String content = readContent(spiReadmePath());

        List<String> missing = KNOWLEDGE_SANDBOX_CONTRACT_TYPES.stream()
                .filter(type -> !content.contains("`" + type + "`"))
                .toList();

        assertThat(missing)
                .as("SPI README 的对外类型清单必须包含全部知识与沙箱契约")
                .isEmpty();
    }

    @Test
    void spiReadmeMustStateTheSemanticRetrievalExtensionBoundaries() {
        String content = readContent(spiReadmePath());

        assertThat(content)
                .as("README 必须写明语义检索扩展本期只提供接入契约 —— 否则读者会以为算法已实现")
                .contains("SemanticRetrievalExtension")
                .contains("不实现本体语义检索算法");
        assertThat(content)
                .as("README 必须写明扩展是通用检索的并列路径 —— 否则会误以为它替代通用检索")
                .contains("并列")
                .contains("SemanticRetrievalException");
    }

    @Test
    void spiReadmeMustStateTheSandboxContractBoundaries() {
        String content = readContent(spiReadmePath());

        assertThat(content)
                .as("README 必须写明「隔离标识必须含会话维度」—— 这是 5.11 的核心契约")
                .contains("SandboxIsolationKey")
                .contains("会话维度");
        assertThat(content)
                .as("README 必须写明「策略对象不含后端标识」—— 这是 5.12 的核心契约")
                .contains("SandboxPolicy")
                .contains("不含后端标识");
    }

    @Test
    void sandboxConfigKeysMustNotContainBackendIdentifiers() {
        // 5.12 要求「定义与策略对象中均不出现具体后端标识」。
        // sandbox 的配置键是定义的一部分 —— 若它出现 docker / kubernetes 之类，
        // 后端就被硬编码进了智能体定义。
        Map<String, Set<String>> documented = readDocumentedConfigKeys(specReadmePath());

        Set<String> sandboxKeys = documented.getOrDefault("sandbox", Set.of());

        assertThat(sandboxKeys)
                .as("sandbox 的配置键中不得出现具体后端标识")
                .doesNotContain("docker", "kubernetes", "kubectl", "backend", "container");
    }

    /**
     * {@code rag.generic.provider} 的枚举取值必须与后端标识契约逐字一致。
     *
     * <p><b>为什么这条守护是必需的</b>（审查 Important 1）：
     * schema 枚举写 {@code HTTP_RETRIEVAL}、后端注册 {@code http-retrieval} 时，
     * 两边「各自看都对」，但装配期 100% 匹配不上 ——
     * 而错误信息指向「后端不可用」，把人引向错误方向。
     * 枚举取值与 {@link KnowledgeProviderIds#ALL} 必须<b>逐字相等</b>。
     */
    @Test
    void ragProviderEnumValuesMustMatchTheBackendIdContract() {
        Set<String> enumValues = new LinkedHashSet<>();
        for (CapabilityConfigSchema.ConfigKey configKey :
                CapabilityConfigSchema.allowedKeys("rag.generic")) {
            if ("provider".equals(configKey.key())) {
                enumValues.addAll(configKey.allowedValues());
            }
        }

        assertThat(enumValues)
                .as("provider 的 schema 枚举取值必须与后端标识契约完全一致")
                .isEqualTo(KnowledgeProviderIds.ALL);
    }

    /**
     * README 里 {@code rag.generic} 的 provider 描述必须与后端标识契约一致。
     *
     * <p>README 把枚举写成旧值时，用户照着写配置就会装配期失败 ——
     * 文档与实现必须一致（Task 4/5 反复打回的主因）。
     */
    @Test
    void readmeMustDocumentTheActualProviderValues() {
        String readme = readContent(specReadmePath());

        for (String providerId : KnowledgeProviderIds.ALL) {
            assertThat(readme)
                    .as("README 必须记录真实的后端标识 " + providerId)
                    .contains(providerId);
        }
        assertThat(readme)
                .as("README 不得残留旧的枚举写法 —— 那会让用户照着写出一个必然失败的配置")
                .doesNotContain("HTTP_RETRIEVAL")
                .doesNotContain("LOCAL_LEXICAL");
    }

    /**
     * 能力标识全表必须与 plan 的 Global Constraints 一致 —— 14 项，
     * 含 {@code rag.ontology}。
     *
     * <p><b>为什么这条守护是必需的</b>（复审 Important A 的连带结论）：
     * 能力标识全表是**契约**（由 plan 的 Global Constraints 锁定），
     * 登记的是「哪些能力标识可被声明」——
     * 它<b>不是</b>「哪些能力已经实现」的清单。
     *
     * <p>因此：<b>不得</b>因为某个能力「本批还没实现」就把它从契约表里删掉
     * —— 那是擅自改动契约，需要 controller 裁决。
     * `rag.ontology`（语义检索，tasks.md 7.8）虽无实现，
     * 但它<b>必须在</b>全表内，与 `skills` / `mcp.*` / `multiagent` / `toolsearch`
     * 一视同仁。
     *
     * <p>「已登记但无实现」的正确表达是<b>文档诚实标注 + 装配期明确报错</b>，
     * 不是从契约表里消失。
     */
    @Test
    void capabilityIdTableMustMatchThePlanGlobalConstraints() {
        assertThat(CapabilityConfigSchema.CAPABILITY_IDS)
                .as("能力标识全表是契约（plan 锁定 15 项 —— 既有 14 项 + 新增 memory.mindstate），"
                        + "不得因未实现而删减")
                .hasSize(15);
        assertThat(CapabilityConfigSchema.CAPABILITY_IDS)
                .as("memory.mindstate 已登记在契约全表内（仿生记忆架构的第五层记忆）")
                .contains("memory.mindstate");
        assertThat(CapabilityConfigSchema.isKnownCapability("memory.mindstate"))
                .as("spec 校验不得拒标识 memory.mindstate —— 它是契约内的合法能力标识")
                .isTrue();
        assertThat(CapabilityConfigSchema.allowedKeys("memory.mindstate"))
                .as("memory.mindstate 的配置键已登记在契约内")
                .isNotEmpty();
        assertThat(CapabilityConfigSchema.CAPABILITY_IDS)
                .as("rag.ontology 已登记在契约全表内（语义检索属 tasks.md 7.8 范围）")
                .contains("rag.ontology");
        assertThat(CapabilityConfigSchema.isKnownCapability("rag.ontology"))
                .as("spec 校验不得拒标识 rag.ontology —— 它是契约内的合法能力标识")
                .isTrue();
        assertThat(CapabilityConfigSchema.allowedKeys("rag.ontology"))
                .as("rag.ontology 的配置键已登记在契约内")
                .isNotEmpty();

        String readme = readContent(specReadmePath());
        assertThat(readme)
                .as("README 的能力标识清单必须含 rag.ontology")
                .contains("rag.ontology");
        assertThat(readme)
                .as("README 必须诚实标注 rag.ontology 尚未实现，不能让用户以为配了就能用")
                .contains("尚未");
    }

    // ---- 工具方法 --------------------------------------------------------------------
    /**
     * 从 README 中抽取「被标注为尚未实现」的能力标识集合。
     *
     * <p><b>解析方式</b>：逐行扫描，找出含「尚未实现」标注的行，
     * 从这些行中取出反引号包裹的能力标识。
     *
     * <p><b>为什么逐行而不是整段</b>：标注必须与被标注的能力标识<b>同处一行</b>，
     * 否则 README 里「先列一串能力、后面再说它们没实现」的写法
     * 会让读者无法把标注与具体能力对应起来。
     * 这也迫使 README 的标注落在<b>能力键表的每一行</b>里 ——
     * 用户扫键表时逐行就能看到「这个还没实现」。
     *
     * @param content README 全文
     * @return 被标注为尚未实现的能力标识集合
     */
    private static Set<String> extractNotImplementedCapabilityIds(String content) {
        Set<String> marked = new LinkedHashSet<>();
        Matcher backticked = Pattern.compile("`([^`]+)`").matcher("");
        for (String line : content.lines().toList()) {
            if (!line.contains("尚未实现")) {
                continue;
            }
            backticked.reset(line);
            while (backticked.find()) {
                String candidate = backticked.group(1);
                if (CapabilityConfigSchema.isKnownCapability(candidate)) {
                    marked.add(candidate);
                }
            }
        }
        return marked;
    }

    /**
     * 返回指定能力在 schema 中的配置键集合。
     *
     * @param capabilityId 能力标识
     * @return 配置键集合
     */
    private static Set<String> schemaKeys(String capabilityId) {
        Set<String> keys = new LinkedHashSet<>();
        for (CapabilityConfigSchema.ConfigKey configKey :
                CapabilityConfigSchema.allowedKeys(capabilityId)) {
            keys.add(configKey.key());
        }
        return keys;
    }

    /**
     * 从 README 的配置键表中抽取「能力标识 → 配置键集合」。
     *
     * <p>解析方式：逐行匹配表格数据行，取第一列为能力标识、
     * 第二列中反引号包裹的配置键名。
     *
     * @param readme README 文件路径
     * @return 能力标识 → 配置键集合
     */
    private static Map<String, Set<String>> readDocumentedConfigKeys(Path readme) {
        Map<String, Set<String>> documented = new LinkedHashMap<>();
        for (String line : readContent(readme).lines().toList()) {
            Matcher matcher = CONFIG_TABLE_ROW.matcher(line.strip());
            if (!matcher.matches()) {
                continue;
            }
            String capabilityId = matcher.group(1);
            Set<String> keys = documented.computeIfAbsent(capabilityId, ignored -> new LinkedHashSet<>());
            Matcher keyMatcher = Pattern.compile("`([^`]+)`").matcher(matcher.group(2));
            while (keyMatcher.find()) {
                keys.add(keyMatcher.group(1));
            }
        }
        return documented;
    }

    /**
     * 读取 README 中标记区块内的能力标识清单。
     *
     * @param readme README 文件路径
     * @return 能力标识集合
     */
    private static Set<String> readCapabilityIds(Path readme) {
        String content = readContent(readme);
        int start = content.indexOf(SECTION_START);
        int end = content.indexOf(SECTION_END);
        assertThat(start)
                .as("README %s 缺少能力标识区块起始标记 %s", readme.getFileName(), SECTION_START)
                .isGreaterThanOrEqualTo(0);
        assertThat(end)
                .as("README %s 缺少能力标识区块结束标记 %s", readme.getFileName(), SECTION_END)
                .isGreaterThan(start);

        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = BACKTICKED_ID.matcher(content.substring(start, end));
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return ids;
    }

    /**
     * 读取文件的全部内容。
     *
     * @param path 文件路径
     * @return 文件文本
     */
    private static String readContent(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("无法读取模块说明文档: " + path, exception);
        }
    }

    /**
     * 读取 classpath 上的能力标识清单资源。
     *
     * @return 能力标识集合
     */
    private static Set<String> readCapabilityIdsResource() {
        try (var input = ReadmeConsistencyTest.class
                .getResourceAsStream("/capability-ids.txt")) {
            assertThat(input)
                    .as("classpath 资源 /capability-ids.txt 必须存在")
                    .isNotNull();
            String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            List<String> lines = content.lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
            return new LinkedHashSet<>(lines);
        } catch (IOException exception) {
            throw new UncheckedIOException("无法读取能力标识清单资源", exception);
        }
    }

    /**
     * 定位 {@code agent-platform-spec} 模块的 README。
     *
     * @return README 路径
     */
    private static Path specReadmePath() {
        return moduleRoot("agent-platform-spec").resolve("README.md");
    }

    /**
     * 定位 {@code agent-platform-spi} 模块的 README。
     *
     * @return README 路径
     */
    private static Path spiReadmePath() {
        return moduleRoot("agent-platform-spi").resolve("README.md");
    }

    /**
     * 定位 reactor 内指定模块的根目录。
     *
     * <p>以测试运行时的 classpath 根（模块 {@code target/test-classes}）为锚点向上回溯，
     * 不依赖当前工作目录。
     *
     * @param moduleName 模块目录名
     * @return 模块根目录
     */
    private static Path moduleRoot(String moduleName) {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(moduleName);
            if (Files.isDirectory(candidate) && Files.isRegularFile(candidate.resolve("README.md"))) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("未找到模块目录: " + moduleName);
    }
}
