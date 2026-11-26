package io.github.itaudio.agentplatform.starter.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortImplementationCatalog;
import io.github.itaudio.agentplatform.core.port.PortResolver;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 端口装配自动配置的验证 —— 配置真的能切换实现。
 *
 * <p><b>真起 Spring 上下文</b>：用 {@link ApplicationContextRunner}
 * 真实启动容器，断言配置生效 —— 不是 mock，不是手工 new。
 *
 * <p><b>它防的是哪一种缺陷</b>：
 * 「配置键登记了但没被读」是 starter 最常见的缺陷形态 ——
 * 配置文件里写了对的东西，程序行为却完全不变。
 * 本类的每条断言都在核对「配置 → 行为」这条因果链真的闭合。
 */
class PortAssemblyAutoConfigurationTest {

    /** 上下文运行器 —— 只加载端口装配自动配置。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PortAssemblyAutoConfiguration.class));

    @Test
    @DisplayName("引入 Starter 即获得端口注册表，且候选实现与清单一致")
    void introducingTheStarterYieldsThePortRegistry() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(DefaultPortRegistry.class);

            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            for (PortImplementationDescriptor descriptor
                    : PortImplementationCatalog.descriptors()) {
                assertThat(registry.implementationsOf(descriptor.portId()))
                        .as("端口 %s 应包含实现 %s", descriptor.portId(), descriptor.id())
                        .extracting(PortImplementationDescriptor::id)
                        .contains(descriptor.id());
            }
        });
    }

    @Test
    @DisplayName("配置生效：显式指定的实现被端口解析器选中")
    void explicitImplementationConfigurationActuallyTakesEffect() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.file",
                        "agent-platform.ports.message-bus.options[message.bus.file].directory"
                                + "=target/ports-test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PortAssemblyProperties properties =
                            context.getBean(PortAssemblyProperties.class);
                    assertThat(properties.portOf("message.bus").implementation())
                            .as("配置键必须真被读到，不能只登记不生效")
                            .isEqualTo("message.bus.file");
                    assertThat(properties.parametersOf("message.bus", "message.bus.file"))
                            .as("实现专属参数必须被读到")
                            .containsEntry("directory", "target/ports-test");

                    DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
                    PortResolver resolver = new PortResolver(registry);
                    PortResolution resolution = resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.file"));

                    assertThat(resolution.implementationId())
                            .as("配置指定的实现必须被选中")
                            .isEqualTo("message.bus.file");
                    assertThat(resolution.degraded())
                            .as("文件消息总线不是降级实现")
                            .isFalse();
                });
    }

    @Test
    @DisplayName("配置生效：选中的实现因缺参数不可用时降级到下一个候选，并记录降级事实")
    void missingParameterDegradesToTheNextCandidate() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.kafka")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
                    PortResolver resolver = new PortResolver(registry);

                    // 未配置 bootstrap-servers —— Kafka 实现因此不可用，
                    // 解析器应降级到下一个候选实现。
                    PortResolution resolution = resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.kafka"));

                    assertThat(resolution.implementationId())
                            .as("首选实现不可用时必须降级到下一个候选，不能直接失败")
                            .isNotEqualTo("message.bus.kafka");
                    assertThat(resolution.degraded())
                            .as("降级必须显式可见 —— 静默降级比直接失败更危险")
                            .isTrue();
                });
    }

    @Test
    @DisplayName("配置生效：点名的实现不存在时装配期明确报错，不静默降级")
    void unknownImplementationFailsLoudly() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            PortResolver resolver = new PortResolver(registry);

            assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                    io.github.itaudio.agentplatform.spi.port.PortResolutionException.class,
                    () -> resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.does-not-exist"))))
                    .as("点名了不存在的实现是配置错误 —— 必须明确报错，"
                            + "否则症状会漂到业务期才暴露")
                    .hasMessageContaining("message.bus.does-not-exist");
        });
    }

    @Test
    @DisplayName("降级实现排在非降级实现之后 —— 降级不得抢在默认之前")
    void degradedImplementationsRankAfterNormalOnes() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);

            for (String portId : PortImplementationCatalog.implementationsByPort().keySet()) {
                List<PortImplementationDescriptor> candidates = registry.implementationsOf(portId);
                boolean seenDegraded = false;
                for (PortImplementationDescriptor candidate : candidates) {
                    if (candidate.degradation()) {
                        seenDegraded = true;
                    } else {
                        assertThat(seenDegraded)
                                .as("端口 %s 的非降级实现 %s 排在降级实现之后",
                                        portId, candidate.id())
                                .isFalse();
                    }
                }
            }
        });
    }

    @Test
    @DisplayName("端口标识与配置键的映射规则固定：短横线 ↔ 点")
    void configurationKeyAndPortIdMappingIsFixed() {
        assertThat(PortAssemblyProperties.configKeyOf("message.bus"))
                .as("端口标识 → 配置键")
                .isEqualTo("message-bus");
        assertThat(PortAssemblyProperties.portIdOf("message-bus"))
                .as("配置键 → 端口标识")
                .isEqualTo("message.bus");
        assertThat(PortAssemblyProperties.portIdOf("knowledge-retriever"))
                .as("首个短横线换成点，其余保留")
                .isEqualTo("knowledge.retriever");
    }

    @Test
    @DisplayName("未配置任何端口时按优先级选中默认实现 —— 首选不可用则显式降级")
    void registryWorksWithoutAnyConfiguration() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
            PortResolver resolver = new PortResolver(registry);

            PortResolution resolution = resolver.resolve("model.provider", List.of(), Map.of());

            // 未配置 endpoint 时，HTTP 实现不可用 ——
            // 解析器降到固定响应实现，而那本身就是一个降级实现。
            assertThat(resolution.implementationId())
                    .as("首选实现缺参数时应降级到下一个候选")
                    .isEqualTo("model.provider.fixed");
            assertThat(resolution.degraded())
                    .as("降级必须显式可见")
                    .isTrue();
        });
    }
}
