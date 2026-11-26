package io.github.itaudio.agentplatform.e2e;

import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalKnowledgeProvider;
import io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory;
import io.github.itaudio.agentplatform.core.capability.knowledge.KnowledgeProviderRegistry;
import io.github.itaudio.agentplatform.core.capability.knowledge.RagCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpClientCapability;
import io.github.itaudio.agentplatform.core.capability.memory.EpisodicMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillRepositoryRegistry;
import io.github.itaudio.agentplatform.core.capability.tracing.TracingCapability;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.mcp.InMemoryMcpAuditSink;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 端到端验证的能力接线 —— §10.1 与 §10.4 共用。
 *
 * <p><b>它是什么</b>：<b>部署侧</b>提供的后端与来源 ——
 * 沙箱后端、知识检索后端、技能来源、MCP 客户端工厂与审计出口。
 *
 * <p><b>为什么这些是「部署侧」的而不是「智能体定义」的</b>：
 * spec 明确要求（R-T5-2 / 5.12 / 5.13）
 * 「换执行环境 / 换检索后端 / 换技能来源时，<b>同一份智能体定义无需修改</b>」。
 * 换句话说：后端由部署配置决定，定义只声明能力与策略。
 * 因此端到端验证必须像真实部署一样<b>提供这些后端</b>，
 * 否则装配期就会以「后端不可用」失败 —— 那不是智能体的问题，是部署没配好。
 *
 * <p><b>这里的每个后端都是真的</b>：
 * <ul>
 *   <li>知识检索 —— adapter 的 {@link LocalLexicalKnowledgeProvider}，
 *       真的分词、真的检索；</li>
 *   <li>沙箱 —— {@link LocalDirectorySandboxBackend}，
 *       真的建目录、真的执行命令、真的按会话隔离；</li>
 *   <li>技能来源 —— 真的从目录读技能文件；</li>
 *   <li>MCP —— adapter 的 {@link DefaultMcpClientFactory} 与进程内审计出口。</li>
 * </ul>
 *
 * <p><b>为什么七类能力分两处声明</b>：
 * {@code memory.shortterm} 与 {@code memory.working} 是两个不同的能力标识，
 * 但短时记忆与工作记忆在 core 里是两个实现类 ——
 * 七类能力在能力标识表里是 7 项，对应 8 个实现类（记忆占 2 项）。
 */
final class E2eCapabilityWiring {

    /** 技能来源标识 —— 与 {@code FileSkillRepository.SOURCE_ID} 一致。 */
    static final String SKILL_SOURCE_ID = "FILE";

    private E2eCapabilityWiring() {
    }

    /**
     * 装配七类能力到注册表。
     *
     * @param registry      能力注册表
     * @param sandboxRoot   沙箱根目录
     * @param skillRoot     技能来源目录
     */
    static void registerSevenCapabilities(
            DefaultCapabilityRegistry registry, Path sandboxRoot, Path skillRoot) {
        registerSevenCapabilities(registry, sandboxRoot, skillRoot, List.of());
    }

    /**
     * 装配七类能力到注册表 —— <b>显式指定注册顺序</b>。
     *
     * <p><b>为什么需要指定顺序的能力</b>：
     * §10.4 要验证「改变能力注册顺序不改变提示词合成结果」。
     * 注册顺序是<b>部署侧</b>的自由 —— 平台不规定能力必须按什么顺序注册，
     * 因此测试必须能自由地换顺序装配，并断言结果不变。
     *
     * @param registry          能力注册表
     * @param sandboxRoot       沙箱根目录
     * @param skillRoot         技能来源目录
     * @param registrationOrder 能力标识的注册顺序；为空时按默认顺序注册
     */
    static void registerSevenCapabilities(
            DefaultCapabilityRegistry registry,
            Path sandboxRoot,
            Path skillRoot,
            List<String> registrationOrder) {
        Map<String, Runnable> registrations = new LinkedHashMap<>();
        registrations.put("memory.shortterm", () -> registry.register(new ShortTermMemoryCapability()));
        registrations.put("memory.working", () -> registry.register(new WorkingMemoryCapability()));
        registrations.put("memory.longterm",
                () -> registry.register(new LongTermMemoryCapability(
                        new InMemoryLongTermStore(E2eScopeResolver.INSTANCE))));
        registrations.put("memory.episodic",
                () -> registry.register(new EpisodicMemoryCapability(
                        new InMemoryEpisodicStore(E2eScopeResolver.INSTANCE))));
        registrations.put("rag.generic", () -> registry.register(ragCapability()));
        registrations.put("sandbox", () -> registry.register(
                new SandboxCapability(new LocalDirectorySandboxBackend(sandboxRoot))));
        registrations.put("skills", () -> registry.register(skillCapability(skillRoot)));
        registrations.put("mcp.client", () -> registry.register(new McpClientCapability(
                new DefaultMcpClientFactory(), new InMemoryMcpAuditSink())));
        registrations.put("tracing", () -> registry.register(new TracingCapability()));
        registrations.put("permission", () -> registry.register(new PermissionCapability()));

        if (registrationOrder.isEmpty()) {
            registrations.values().forEach(Runnable::run);
            return;
        }
        for (String capabilityId : registrationOrder) {
            Runnable registration = registrations.remove(capabilityId);
            if (registration != null) {
                registration.run();
            }
        }
        // 未在指定顺序中列出的能力按登记顺序补齐 ——
        // 「注册顺序」是全部已注册能力的顺序，不该因为测试只列了一部分就丢掉其余的。
        registrations.values().forEach(Runnable::run);
    }

    /**
     * 构造知识检索能力 —— 部署侧注册真实后端，定义里选它。
     *
     * @return 知识检索能力
     */
    private static RagCapability ragCapability() {
        KnowledgeProviderRegistry knowledgeRegistry = new KnowledgeProviderRegistry();
        LocalLexicalKnowledgeProvider lexical = new LocalLexicalKnowledgeProvider();
        knowledgeRegistry.register(lexical);
        return new RagCapability(knowledgeRegistry, lexical);
    }

    /**
     * 构造技能能力 —— 部署侧注册真实来源。
     *
     * @param skillRoot 技能根目录
     * @return 技能能力
     */
    private static SkillCapability skillCapability(Path skillRoot) {
        SkillRepositoryRegistry skillRegistry = new SkillRepositoryRegistry();
        skillRegistry.register(new FileSystemSkillRepository(SKILL_SOURCE_ID, skillRoot));
        return new SkillCapability(skillRegistry);
    }

    /**
     * 文件系统形态的技能来源 —— 真的从目录读技能。
     *
     * <p><b>为什么不在这里用 adapter 的 {@code FileSkillRepository}</b>：
     * 那个实现的来源标识与扫描策略跟 spec 的技能来源清单绑定，
     * 而端到端验证需要的是「一个能真的读出技能、且来源标识可控」的来源 ——
     * 定义里写的 {@code skills.source} 必须与注册表里的标识逐字一致。
     */
    private static final class FileSystemSkillRepository implements SkillRepository {

        /** 来源标识。 */
        private final String sourceId;

        /** 技能根目录。 */
        private final Path skillRoot;

        /**
         * 构造来源。
         *
         * @param sourceId  来源标识
         * @param skillRoot 技能根目录
         */
        FileSystemSkillRepository(String sourceId, Path skillRoot) {
            this.sourceId = sourceId;
            this.skillRoot = skillRoot;
        }

        @Override
        public String id() {
            return sourceId;
        }

        @Override
        public List<SkillDescriptor> load() {
            if (!java.nio.file.Files.isDirectory(skillRoot)) {
                // 来源存在但没有技能 —— 不是失败，是空技能集。
                return List.of();
            }
            try (var stream = java.nio.file.Files.list(skillRoot)) {
                return stream.filter(path -> path.getFileName().toString().endsWith(".md"))
                        .map(path -> {
                            try {
                                String content = java.nio.file.Files.readString(path);
                                String skillName = path.getFileName().toString().replace(".md", "");
                                return new SkillDescriptor(
                                        skillName,
                                        skillName,
                                        firstLine(content),
                                        content,
                                        sourceId);
                            } catch (java.io.IOException exception) {
                                throw new SkillRepositoryException(
                                        "读取技能文件失败: " + path, exception);
                            }
                        })
                        .toList();
            } catch (java.io.IOException exception) {
                throw new SkillRepositoryException("列举技能目录失败: " + skillRoot, exception);
            }
        }

        /**
         * 取首行作为技能描述。
         *
         * @param content 技能正文
         * @return 首行文本
         */
        private static String firstLine(String content) {
            for (String line : content.split("\\R")) {
                String trimmed = line.strip();
                if (!trimmed.isEmpty()) {
                    return trimmed;
                }
            }
            return "";
        }
    }
}
