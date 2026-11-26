package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortResolver;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.server.config.PlatformServerConfiguration;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolutionException;
import io.github.itaudio.agentplatform.starter.port.PortAssemblyAutoConfiguration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 平台服务的端口装配接线守护。
 *
 * <p><b>它防的是哪类缺陷</b>：平台服务与 Starter 是<b>两条并列的部署路径</b>，
 * 各自有自己的能力注册表 Bean。若只有 Starter 那条接了端口注册表与部署配置，
 * 平台服务就会「看起来正常」——
 * 智能体装得上、能力也齐，只是端口落点悄悄走了默认实现。
 *
 * <p><b>为什么这层差异是危险的</b>：
 * 同一个 {@code agent.yaml} 在两种部署形态下连不同的后端，
 * 而运维方以为它们一致 ——
 * 「平台部署」与「业务工程嵌入」跑出两套行为，排查时极难定位。
 *
 * <p><b>为什么走 Spring 容器</b>：
 * 直接 {@code new} 出配置类只能证明「那个方法能跑」；
 * 证明不了「容器里的那个 Bean 确实接到了端口注册表」。
 */
class PlatformServerPortWiringTest {

    /** 上下文运行器 —— 加载平台配置与端口装配自动配置。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PortAssemblyAutoConfiguration.class))
            .withUserConfiguration(PlatformServerConfiguration.class);

    @Test
    @DisplayName("平台服务接入了端口注册表 —— 端口实现可被容器查到")
    void theServerWiresThePortRegistry() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            assertThat(context.getBeanNamesForType(PortRegistry.class))
                    .as("平台服务必须接入端口注册表 —— 否则端口选型在平台部署形态下不生效")
                    .isNotEmpty();
            assertThat(context.getBean(DefaultCapabilityRegistry.class))
                    .as("能力注册表必须能从容器取到")
                    .isNotNull();
        });
    }

    @Test
    @DisplayName("平台服务未配置端口时也能正常启动 —— 端口是可选依赖")
    void theServerStartsWithoutAnyPortConfiguration() {
        runner.run(context -> {
            assertThat(context)
                    .as("未配置任何端口时不得启动失败 —— 端口装配是可选能力")
                    .hasNotFailed();
            assertThat(context.getBean(DefaultCapabilityRegistry.class)
                    .registeredCapabilityIds())
                    .as("默认能力仍须注册 —— 端口配置的有无不影响能力装配")
                    .isNotEmpty();
        });
    }

    @Test
    @DisplayName("平台服务配了未知端口实现时解析期失败 —— 配错不能静默")
    void unknownPortImplementationFailsAtResolution() {
        runner.withPropertyValues(
                        "agent-platform.ports.message-bus.implementation=message.bus.does-not-exist")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    DefaultPortRegistry registry = context.getBean(DefaultPortRegistry.class);
                    PortResolver resolver = new PortResolver(registry);

                    assertThatThrownBy(() -> resolver.resolve(
                            "message.bus", List.of(),
                            Map.of("message.bus", "message.bus.does-not-exist")))
                            .as("点名了不存在的实现是配置错误 —— "
                                    + "必须在解析期明确报错，否则症状会漂到业务期才暴露")
                            .isInstanceOf(PortResolutionException.class)
                            .hasMessageContaining("message.bus.does-not-exist");
                });
    }
}
