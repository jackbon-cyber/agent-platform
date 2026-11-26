package io.github.itaudio.agentplatform.starter.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.model.bridge.ModelBridgeRegistrar;
import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 端口装配的端到端验证 —— 从部署配置一路走到审计快照。
 *
 * <p><b>它守的是完整因果链</b>：
 * 配置文件里写了「这个端口用哪个实现」，
 * 那条配置必须<b>真的</b>决定装配结果，
 * 并且那个结果必须<b>真的</b>出现在快照里 ——
 * 否则「部署配置决定后端」就只是一句写在文档里的话。
 *
 * <p><b>为什么快照是最后一环</b>：
 * 快照是「这次装配到底用了什么」的<b>审计凭据</b>。
 * 若配置影响了装配却没进快照，
 * 事后排查时看到的是「用了某个实现」却看不到「因为配置了什么」，
 * 那份配置就等于不存在。
 */
class PortAssemblyEndToEndTest {

    /** 框架侧模型标识 —— 装配时必须能被框架解析。 */
    private static final String MODEL_ID = "openai:gpt-4o";

    /** 模型提供方标识 —— 降级链上的一项。 */
    private static final String MODEL_PROVIDER_ID = "model.provider.fixed";

    /** 上下文运行器 —— 加载 Starter 的全部自动配置。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    io.github.itaudio.agentplatform.starter.AgentPlatformAutoConfiguration.class,
                    PortAssemblyAutoConfiguration.class));

    /**
     * 把一个可解析的模型注册到框架的模型注册表。
     *
     * <p><b>为什么端到端测试需要它</b>：
     * 框架在装配时就要解析模型标识（{@code provider:model}），
     * 解析不了会直接失败 —— 那会让装配在走到「记录快照」之前就中断，
     * 而快照正是本测试要验证的对象。
     * 注册一个走平台网关的固定响应模型，
     * 让装配能走完 —— 模型响应内容与本测试无关。
     */
    @BeforeEach
    void registerResolvableModel() {
        ModelBridgeRegistrar.register(
                new FixedResponseGateway(), MODEL_ID, List.of(MODEL_PROVIDER_ID));
    }

    @Test
    @DisplayName("端到端 部署配置决定端口落点，且落点被记进装配快照")
    void deploymentConfigurationDeterminesThePortAndLandsInTheSnapshot() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.file",
                        "agent-platform.ports.message-bus.options[message.bus.file].directory"
                                + "=target/e2e-ports")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    DefaultCapabilityRegistry registry =
                            context.getBean(DefaultCapabilityRegistry.class);
                    AgentAssembler assembler = AgentAssembler.create(registry);
                    RecordingSnapshotStore snapshotStore = new RecordingSnapshotStore();

                    assembler.assemble(specWithoutPortDeclaration(),
                            contextWith(snapshotStore));

                    List<PortResolution> resolutions = snapshotStore.lastSnapshot().portResolutions();
                    assertThat(resolutions)
                            .as("部署配置指定的端口必须被解析并记进快照 —— "
                                    + "否则配置影响了装配却查不到依据")
                            .hasSize(1);
                    PortResolution resolution = resolutions.get(0);
                    assertThat(resolution.portId()).isEqualTo("message.bus");
                    assertThat(resolution.implementationId())
                            .as("快照里记的必须是部署配置指定的实现")
                            .isEqualTo("message.bus.file");
                    assertThat(resolution.degraded())
                            .as("文件消息总线不是降级实现")
                            .isFalse();
                });
    }

    @Test
    @DisplayName("端到端 未配置任何端口时快照里没有端口段 —— 没有端口就没有假记录")
    void noConfigurationMeansNoPortResolutions() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            DefaultCapabilityRegistry registry = context.getBean(DefaultCapabilityRegistry.class);
            AgentAssembler assembler = AgentAssembler.create(registry);
            RecordingSnapshotStore snapshotStore = new RecordingSnapshotStore();

            assembler.assemble(specWithoutPortDeclaration(),
                    contextWith(snapshotStore));

            assertThat(snapshotStore.lastSnapshot().portResolutions())
                    .as("未配置端口时不得凭空产生端口记录")
                    .isEmpty();
        });
    }

    @Test
    @DisplayName("端到端 部署配置的点名实现不可用时降级，且降级事实进快照")
    void unavailableConfiguredImplementationDegradesAndIsRecorded() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.kafka")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    DefaultCapabilityRegistry registry =
                            context.getBean(DefaultCapabilityRegistry.class);
                    AgentAssembler assembler = AgentAssembler.create(registry);
                    RecordingSnapshotStore snapshotStore = new RecordingSnapshotStore();

                    assembler.assemble(specWithoutPortDeclaration(),
                            contextWith(snapshotStore));

                    List<PortResolution> resolutions = snapshotStore.lastSnapshot().portResolutions();
                    assertThat(resolutions).hasSize(1);
                    assertThat(resolutions.get(0).degraded())
                            .as("首选实现不可用时降级 —— 且降级事实必须进快照，不能静默")
                            .isTrue();
                });
    }

    /**
     * 构造一个不声明端口选择的智能体定义 —— 用于验证「部署配置独立于定义起作用」。
     *
     * @return 智能体定义
     */
    private static AgentSpec specWithoutPortDeclaration() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("e2e-port-agent", "1.0.0", "端到端端口装配验证", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), null, null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造带快照存储的装配上下文。
     *
     * @param store 快照存储
     * @return 装配上下文
     */
    private static CapabilityContext contextWith(AssemblySnapshotStore store) {
        return new SimpleContext(specWithoutPortDeclaration(), store, new ArrayList<>());
    }

    /**
     * 记录快照的存储 —— 供断言读取最后一次快照。
     */
    private static final class RecordingSnapshotStore implements AssemblySnapshotStore {

        /** 最后一次写入的快照。 */
        private AssemblySnapshot lastSnapshot;

        @Override
        public void save(AssemblySnapshot snapshot) {
            this.lastSnapshot = snapshot;
        }

        @Override
        public void recordFailure(AssemblyFailure failure) {
            // 本测试只关心成功路径 —— 失败记录由其他测试守护。
        }

        @Override
        public java.util.Optional<AssemblySnapshot> findByAgentId(String agentId) {
            return java.util.Optional.ofNullable(lastSnapshot);
        }

        /**
         * 取最后一次快照。
         *
         * @return 快照
         */
        AssemblySnapshot lastSnapshot() {
            return lastSnapshot;
        }
    }

    /**
     * 极简的装配上下文实现 —— 只提供片段收集与快照存储。
     */
    private static final class SimpleContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 快照存储。 */
        private final AssemblySnapshotStore snapshotStore;

        /** 共享片段列表。 */
        private final List<PromptFragment> fragments;

        SimpleContext(AgentSpec spec, AssemblySnapshotStore snapshotStore,
                List<PromptFragment> fragments) {
            this.spec = spec;
            this.snapshotStore = snapshotStore;
            this.fragments = fragments;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-e2e";
        }

        @Override
        public CapabilityAudit audit() {
            return new NoopAudit();
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return snapshotStore;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            fragments.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return new SimpleContext(spec, snapshotStore, fragments);
        }
    }

    /**
     * 固定响应的模型网关 —— 让框架能解析模型标识。
     *
     * <p><b>响应内容与本测试无关</b>：
     * 装配期只解析模型标识，不发起模型调用；
     * 本类只是让解析不失败。
     */
    private static final class FixedResponseGateway implements AiGatewayPort {

        @Override
        public ModelResponse route(ModelRequest request, List<String> fallbackChain) {
            return new ModelResponse("固定响应", 0, 0, "stop", Map.of());
        }
    }

    /**
     * 什么都不做的审计出口。
     */
    private static final class NoopAudit implements CapabilityAudit {

        @Override
        public void record(String action, String detail) {
            // 本测试不关心动作级审计。
        }
    }
}
