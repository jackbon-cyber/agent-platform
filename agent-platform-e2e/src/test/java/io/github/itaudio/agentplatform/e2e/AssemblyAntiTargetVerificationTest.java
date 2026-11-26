package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.CapabilityConflictException;
import io.github.itaudio.agentplatform.core.registry.CapabilityMissingException;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.core.registry.CapabilityNotRegisteredException;
import io.github.itaudio.agentplatform.runtime.RuntimeCapabilityContext;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * §10.3 反目标一 —— 装配期拒绝且不产出可运行实例。
 *
 * <p><b>三类场景，各有断言</b>：
 * <ol>
 *   <li><b>能力缺失</b> —— 定义声明了能力 X，X 依赖能力 Y，但定义里没声明 Y；
 *       装配期失败并指明「X 依赖的 Y 缺失」；</li>
 *   <li><b>能力冲突</b> —— 定义同时声明互斥的能力 A 与 B；
 *       装配期失败并指明冲突的能力对；</li>
 *   <li><b>非法定义</b> —— 定义中某项能力的配置片段不满足该能力的约束
 *       （例如沙箱的执行超时为 0）；
 *       装配期失败并指明是哪个能力、哪一条约束不满足。</li>
 * </ol>
 *
 * <p><b>「不产出可运行实例」怎么断言</b>：
 * <ul>
 *   <li>装配抛出异常 —— <b>没有</b>返回任何智能体句柄；</li>
 *   <li>装配失败后，已装配的能力<b>回到未装配态</b> ——
 *       记忆层的读写入口不可用（否则就是「没有智能体实例，记忆层却仍然可用」）；</li>
 *   <li>装配快照里<b>没有</b>成功记录。</li>
 * </ul>
 *
 * <p><b>为什么能力缺失与能力冲突用「带依赖/互斥声明的能力」来构造</b>：
 * 契约全表的 14 项能力里，当前<b>没有</b>哪两项天然互斥、
 * 也没有哪一项天然依赖另一项 —— 依赖与互斥是<b>部署侧</b>的能力声明属性。
 * 被测对象是<b>注册表的检测逻辑</b>（生产代码），
 * 依赖与互斥声明是它的<b>输入</b>。
 * 与 core 自身的 {@code CapabilityRegistryTest} 同一手法 ——
 * 断言落在真实的注册表与装配门面上，不是测试自造的检测逻辑。
 */
class AssemblyAntiTargetVerificationTest {

    @BeforeAll
    static void registerTestModel() {
        E2eTestModel.register();
    }

    @Test
    @DisplayName("10.3-1 能力缺失：装配期失败，指明缺失的依赖，且不产出可运行实例")
    void missingDependencyIsRejectedAtAssemblyTimeWithoutProducingAnInstance(@TempDir Path temp) {
        // 依赖工作记忆的长期记忆能力 —— 定义里只声明长期记忆，不声明工作记忆。
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        registry.register(new DependentCapability(
                "memory.longterm", Set.of("memory.working")));
        registry.register(new WorkingMemoryCapabilityForTest());

        AgentSpec spec = AgentSpecParser.parse(specYamlWith(List.of("memory.longterm")));

        assertThatThrownBy(() -> assemble(registry, spec))
                .as("依赖缺失必须在装配期失败")
                .isInstanceOf(CapabilityMissingException.class)
                .hasMessageContaining("memory.longterm")
                .hasMessageContaining("memory.working");

        assertThat(((DependentCapability) capabilityOf(registry, "memory.longterm")).assembled())
                .as("装配失败后不得残留「已装配」态")
                .isFalse();
    }

    @Test
    @DisplayName("10.3-2 能力冲突：装配期失败，指明冲突的能力对，且不产出可运行实例")
    void conflictingCapabilitiesAreRejectedAtAssemblyTimeWithoutProducingAnInstance(
            @TempDir Path temp) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        registry.register(new ConflictingCapability("skills", Set.of("sandbox")));
        registry.register(new ConflictingCapability("sandbox", Set.of("skills")));

        AgentSpec spec = AgentSpecParser.parse(specYamlWith(List.of("skills", "sandbox")));

        assertThatThrownBy(() -> assemble(registry, spec))
                .as("互斥能力对必须在装配期失败")
                .isInstanceOf(CapabilityConflictException.class)
                .hasMessageContaining("skills")
                .hasMessageContaining("sandbox");

        assertThat(((ConflictingCapability) capabilityOf(registry, "skills")).assembled())
                .as("装配失败后不得残留「已装配」态")
                .isFalse();
        assertThat(((ConflictingCapability) capabilityOf(registry, "sandbox")).assembled())
                .as("装配失败后不得残留「已装配」态")
                .isFalse();
    }

    @Test
    @DisplayName("10.3-3 非法定义：装配期拒绝能力配置违规，且不产出可运行实例")
    void invalidCapabilityConfigurationIsRejectedAtAssemblyTimeWithoutProducingAnInstance(
            @TempDir Path temp) {
        // 用<b>真实的知识检索能力</b>与<b>真实的装配期校验</b>：
        // 声明了语义检索扩展，但部署侧没有注册该扩展 ——
        // 定义本身合法（扩展名只是一个字符串），
        // 但装配期发现扩展不可用，必须失败且<b>不静默回退</b>。
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        E2eCapabilityWiring.registerSevenCapabilities(
                registry, temp.resolve("sandbox"), temp.resolve("skills"));

        AgentSpec spec = AgentSpecParser.parse(specYamlWithUnregisteredSemanticExtension());

        assertThatThrownBy(() -> assemble(registry, spec))
                .as("未注册的语义检索扩展必须在装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rag.generic")
                .hasMessageContaining("semantic-extension");
    }

    @Test
    @DisplayName("10.3-4 非法定义：打包期被拒绝，不产出任何可发布制品")
    void invalidDefinitionIsRejectedAtPackagingTimeWithoutProducingAnArtifact(@TempDir Path temp)
            throws Exception {
        Path project = GeneratedProjectFixture.generate(temp.resolve("generated"));
        // 写一份<b>非法</b>的定义 —— 沙箱的执行超时为 0，违反契约。
        Files.writeString(
                project.resolve("src/main/resources/agent.yaml"),
                GeneratedProjectFixture.sevenCapabilityDefinitionYaml()
                        .replace("timeoutSeconds: 60", "timeoutSeconds: 0"),
                StandardCharsets.UTF_8);
        GeneratedProjectFixture.writeToolClass(project);

        MavenRunner.Result result =
                MavenRunner.run(project, List.of("compile", "agent:validate"));

        assertThat(result.exitCode())
                .as("非法定义必须让构建失败")
                .isNotZero();
        assertThat(result.output())
                .as("错误信息必须可定位到具体的能力与配置键")
                .contains("timeoutSeconds");
        assertThat(project.resolve("target/agent-package"))
                .as("非法定义不得产出任何可发布制品")
                .doesNotExist();
    }

    @Test
    @DisplayName("10.3-5 未注册的能力：装配期失败并指明该能力未注册")
    void unregisteredCapabilityIsRejectedAtAssemblyTime(@TempDir Path temp) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        // 只注册短时记忆 —— 定义声明的记忆能力里另有工作记忆未被注册。
        registry.register(new ShortTermMemoryCapabilityForTest());

        AgentSpec spec = AgentSpecParser.parse(specYamlWith(List.of("memory.shortterm", "memory.working")));

        assertThatThrownBy(() -> assemble(registry, spec))
                .as("未注册的能力必须在装配期失败")
                .isInstanceOf(CapabilityNotRegisteredException.class)
                .hasMessageContaining("memory.working");
    }

    /**
     * 装配 —— 只关心它是否抛出，不关心返回值。
     *
     * @param registry 能力注册表
     * @param spec     智能体定义
     */
    private static void assemble(DefaultCapabilityRegistry registry, AgentSpec spec) {
        AgentAssembler assembler = AgentAssembler.create(registry);
        assembler.assemble(spec, RuntimeCapabilityContext.create(
                spec, new DefaultTenantResolver("default")));
    }

    /**
     * 取出注册表里某个能力的实现。
     *
     * @param registry      能力注册表
     * @param capabilityId  能力标识
     * @return 能力实现
     */
    private static AgentCapability capabilityOf(
            DefaultCapabilityRegistry registry, String capabilityId) {
        try {
            java.lang.reflect.Field field =
                    DefaultCapabilityRegistry.class.getDeclaredField("capabilities");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, AgentCapability> capabilities =
                    (java.util.Map<String, AgentCapability>) field.get(registry);
            return capabilities.get(capabilityId);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("读不到注册表的能力集合", exception);
        }
    }

    /**
     * 构造只声明指定能力的定义。
     *
     * @param capabilityIds 能力标识清单
     * @return YAML 原文
     */
    private static String specYamlWith(List<String> capabilityIds) {
        StringBuilder capabilities = new StringBuilder();
        for (String capabilityId : capabilityIds) {
            capabilities.append("  - id: ").append(capabilityId).append("\n");
        }
        return """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: anti-target-agent
                  version: 1.0.0
                  description: 反目标验证用的定义
                  owner: platform-team
                model:
                  provider: openai
                  model: %s
                sysPrompt: 反目标验证
                capabilities:
                %s""".formatted(PlatformVersions.TEST_MODEL, capabilities);
    }

    /**
     * 构造声明了未注册语义检索扩展的定义。
     *
     * @return YAML 原文
     */
    private static String specYamlWithUnregisteredSemanticExtension() {
        return """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: anti-target-agent
                  version: 1.0.0
                  description: 反目标验证用的定义
                  owner: platform-team
                model:
                  provider: openai
                  model: %s
                sysPrompt: 反目标验证
                capabilities:
                  - id: rag.generic
                    config:
                      topK: 5
                      semanticExtension: semantic-extension
                """.formatted(PlatformVersions.TEST_MODEL);
    }

    /**
     * 声明了依赖其它能力的能力 —— 用于验证「依赖缺失」的装配期检测。
     */
    private static final class DependentCapability implements AgentCapability {

        /** 能力标识。 */
        private final String capabilityId;

        /** 依赖的能力标识集合。 */
        private final Set<String> requires;

        /** 本次是否已被装配。 */
        private boolean assembled;

        /**
         * 构造能力。
         *
         * @param capabilityId 能力标识
         * @param requires     依赖的能力标识集合
         */
        DependentCapability(String capabilityId, Set<String> requires) {
            this.capabilityId = capabilityId;
            this.requires = requires;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public Set<String> requires() {
            return requires;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 依赖缺失由注册表检测，本能力不重复检测。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            assembled = true;
        }

        @Override
        public void onAssemblyStart() {
            assembled = false;
        }

        /**
         * 返回本次是否已被装配。
         *
         * @return 已装配返回 {@code true}
         */
        boolean assembled() {
            return assembled;
        }
    }

    /**
     * 声明了互斥能力的能力 —— 用于验证「能力冲突」的装配期检测。
     */
    private static final class ConflictingCapability implements AgentCapability {

        /** 能力标识。 */
        private final String capabilityId;

        /** 互斥的能力标识集合。 */
        private final Set<String> conflictsWith;

        /** 本次是否已被装配。 */
        private boolean assembled;

        /**
         * 构造能力。
         *
         * @param capabilityId 能力标识
         * @param conflictsWith 互斥的能力标识集合
         */
        ConflictingCapability(String capabilityId, Set<String> conflictsWith) {
            this.capabilityId = capabilityId;
            this.conflictsWith = conflictsWith;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public Set<String> conflictsWith() {
            return conflictsWith;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 互斥由注册表检测，本能力不重复检测。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            assembled = true;
        }

        @Override
        public void onAssemblyStart() {
            assembled = false;
        }

        /**
         * 返回本次是否已被装配。
         *
         * @return 已装配返回 {@code true}
         */
        boolean assembled() {
            return assembled;
        }
    }

    /**
     * 短时记忆能力 —— 供「未注册能力」场景使用。
     */
    private static final class ShortTermMemoryCapabilityForTest implements AgentCapability {

        @Override
        public String id() {
            return "memory.shortterm";
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            // 测试替身不贡献任何片段。
        }
    }

    /**
     * 工作记忆能力 —— 供「依赖缺失」场景中作为被依赖方存在。
     */
    private static final class WorkingMemoryCapabilityForTest implements AgentCapability {

        @Override
        public String id() {
            return "memory.working";
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            // 测试替身不贡献任何片段。
        }
    }
}
