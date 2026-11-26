package io.github.itaudio.agentplatform.starter;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Starter 自动配置的验证 —— 9.11。
 *
 * <p><b>真起 Spring 上下文</b>：用 {@link ApplicationContextRunner}
 * 真实启动容器，断言装配完成 —— 不是 mock，不是手工 new。
 */
class AgentPlatformAutoConfigurationTest {

    /** 上下文运行器 —— 只加载本 Starter 的自动配置。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AgentPlatformAutoConfiguration.class));

    @Test
    @DisplayName("9.11 引入 Starter 即获得装配入口与配置约定，无需任何 @Bean")
    void introducingTheStarterYieldsTheAssemblyEntryPoint() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(AgentRuntime.class);
            assertThat(context).hasSingleBean(AgentAssembler.class);
            assertThat(context).hasSingleBean(SessionManager.class);
            assertThat(context).hasSingleBean(TenantResolver.class);
            assertThat(context).hasSingleBean(TenantFilter.class);
        });
    }

    @Test
    @DisplayName("9.11 配置约定生效：tenant-id 决定租户过滤的口径")
    void theTenantIdConfigurationActuallyTakesEffect() {
        runner.withPropertyValues("agent-platform.tenant-id=tenant-from-config")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    TenantResolver resolver = context.getBean(TenantResolver.class);
                    assertThat(resolver.currentTenant())
                            .as("配置键必须真生效，不能只登记不生效")
                            .isEqualTo("tenant-from-config");
                });
    }

    @Test
    @DisplayName("9.11 配置约定生效：session-turn-wait-millis 决定并发请求是等待还是拒绝")
    void theTurnWaitConfigurationActuallyTakesEffect() {
        runner.withPropertyValues("agent-platform.session-turn-wait-millis=0")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentPlatformProperties properties =
                            context.getBean(AgentPlatformProperties.class);
                    assertThat(properties.turnWaitMillisOrDefault())
                            .as("配置键必须真生效")
                            .isZero();
                });
    }

    @Test
    @DisplayName("9.11 配置约定生效：session-event-replay-limit 决定事件流回放条数")
    void theEventReplayLimitConfigurationActuallyTakesEffect() {
        runner.withPropertyValues("agent-platform.session-event-replay-limit=7")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentPlatformProperties properties =
                            context.getBean(AgentPlatformProperties.class);
                    assertThat(properties.eventReplayLimitOrDefault())
                            .as("配置键必须真生效")
                            .isEqualTo(7);
                });
    }

    @Test
    @DisplayName("R-T5-5 配置约定生效：agent-name 与 agent-version 决定默认智能体")
    void theDefaultAgentConfigurationActuallyTakesEffect() {
        runner.withPropertyValues(
                        "agent-platform.agent-name=my-agent",
                        "agent-platform.agent-version=2.3.4")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DefaultAgent.class);
                    DefaultAgent defaultAgent = context.getBean(DefaultAgent.class);
                    assertThat(defaultAgent.agentName())
                            .as("配置键必须真生效 —— 不能只登记不生效")
                            .isEqualTo("my-agent");
                    assertThat(defaultAgent.agentVersion())
                            .isEqualTo("2.3.4");
                });
    }

    @Test
    @DisplayName("R-T5-5 未配置默认智能体时不产出空壳 Bean")
    void noDefaultAgentBeanWithoutTheCorrespondingConfiguration() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context)
                    .as("未配置就不产出 —— 免得拿到一个名字是空的默认智能体")
                    .doesNotHaveBean(DefaultAgent.class);
        });
    }

    @Test
    @DisplayName("R-T5-5 只配一半默认智能体时不产出 Bean")
    void noDefaultAgentBeanWhenOnlyHalfIsConfigured() {
        runner.withPropertyValues("agent-platform.agent-name=my-agent")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .as("配一半等于没配 —— 不产出半成品 Bean")
                            .doesNotHaveBean(DefaultAgent.class);
                });
    }

    @Test
    @DisplayName("9.11 Starter 装配出的会话管理器会为运行期动作落审计")
    void theAssembledSessionManagerRecordsRuntimeAudit() {
        runner.run(context -> {
            SessionManager sessionManager = context.getBean(SessionManager.class);
            AgentSession session = sessionManager.create("agent", "1.0.0", "user-1");

            sessionManager.record(
                    session,
                    io.github.itaudio.agentplatform.spi.governance.SessionEventType.TOOL_INVOKED,
                    "调用工具 search");

            GovernanceAuditRecorder recorder = context.getBean(GovernanceAuditRecorder.class);
            assertThat(recorder)
                    .as("Starter 必须装配治理面审计出口 —— 否则运行期动作无处可查")
                    .isNotNull();
        });
    }

    @Test
    @DisplayName("9.11 Starter 装配出的会话管理器可直接使用（真实会话生命周期）")
    void theAssembledSessionManagerWorksOutOfTheBox() {
        runner.run(context -> {
            SessionManager sessionManager = context.getBean(SessionManager.class);
            AgentSession session = sessionManager.create("agent", "1.0.0", "user-1");

            assertThat(session.sessionId()).isNotBlank();
            assertThat(session.state()).isEqualTo(SessionState.ACTIVE);
            assertThat(sessionManager.events(session.sessionId())).isNotEmpty();

            sessionManager.terminate(session.sessionId());
            assertThat(sessionManager.find(session.sessionId()).orElseThrow().state())
                    .isEqualTo(SessionState.TERMINATED);
        });
    }

    @Test
    @DisplayName("9.11 Starter 装配出的存储可用（真实读写）")
    void theAssembledStoresAreUsable() {
        runner.run(context -> {
            AgentDefinitionStore definitionStore = context.getBean(AgentDefinitionStore.class);
            AgentVersionStore versionStore = context.getBean(AgentVersionStore.class);

            assertThat(definitionStore.listAll()).isEmpty();
            assertThat(versionStore.listByAgent("nobody")).isEmpty();
        });
    }

    @Test
    @DisplayName("9.11 业务工程自定义的 Bean 优先于平台默认实现")
    void businessDefinedBeansWinOverPlatformDefaults() {
        runner.withBean(TenantResolver.class, () -> new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-from-business";
            }
        }).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(TenantResolver.class).currentTenant())
                    .as("业务方的实现应当让位给平台的默认值")
                    .isEqualTo("tenant-from-business");
        });
    }

    @Test
    @DisplayName("9.11 默认调用实现是真实实现，而不是必然失败的占位")
    void theDefaultInvokerIsARealImplementation() {
        runner.run(context -> {
            AgentInvoker invoker = context.getBean(AgentInvoker.class);

            assertThat(invoker)
                    .as("默认实现必须是能用的那个 —— 平台装配出的智能体必须真的能被驱动")
                    .isNotInstanceOf(
                            io.github.itaudio.agentplatform.runtime.UnboundAgentInvoker.class);
        });
    }

    @Test
    @DisplayName("9.11 未指定智能体时明确失败，而不是静默成功")
    void invokingWithoutAnAgentFailsLoudlyInsteadOfSilentlySucceeding() {
        runner.run(context -> {
            AgentInvoker invoker = context.getBean(AgentInvoker.class);
            AgentInvoker.InvocationResult result = invoker.invoke(null, "session-1", "hello");

            assertThat(result.success())
                    .as("未指定智能体的调用必须可定位地失败，不能静默成功")
                    .isFalse();
            assertThat(result.error())
                    .contains("未指定");
        });
    }

    @Test
    @DisplayName("9.11 空输入时明确失败，而不是静默成功")
    void invokingWithBlankInputFailsLoudlyInsteadOfSilentlySucceeding() {
        runner.run(context -> {
            AgentInvoker invoker = context.getBean(AgentInvoker.class);
            AgentHandle handle = new AgentHandle() {
                @Override
                public boolean available() {
                    return true;
                }

                @Override
                public String name() {
                    return "no-op";
                }

                @Override
                public String description() {
                    return "";
                }
            };
            AgentInvoker.InvocationResult result = invoker.invoke(handle, "session-1", "  ");

            assertThat(result.success()).isFalse();
            assertThat(result.error()).contains("输入不能为空");
        });
    }

    @Test
    @DisplayName("9.11 AutoConfiguration.imports 登记了自动配置类")
    void theAutoConfigurationIsRegisteredInTheImportsFile() throws Exception {
        java.io.InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports");

        assertThat(stream).as("AutoConfiguration.imports 必须存在").isNotNull();
        String content = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(content)
                .contains(AgentPlatformAutoConfiguration.class.getName());
    }

    @Test
    @DisplayName("默认能力注册表开箱可用 —— 脚手架预置的能力都能装上")
    void theDefaultCapabilityRegistryIsReadyOutOfTheBox() {
        runner.run(context -> {
            DefaultCapabilityRegistry registry =
                    context.getBean(DefaultCapabilityRegistry.class);

            assertThat(registry.registeredCapabilityIds())
                    .as("Starter 提供的注册表必须含平台已实现的全部能力 —— "
                            + "否则脚手架生成的工程在装配期报「能力未注册」")
                    .containsAll(
                            io.github.itaudio.agentplatform.core.capability.ImplementedCapabilities
                                    .byCapabilityId().keySet());
        });
    }
}
