package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.ImplementedCapabilities;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.server.config.PlatformServerConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * 平台服务的默认能力装配守护。
 *
 * <p><b>它防的是哪类缺陷</b>：平台服务曾经提供的是一个<b>空</b>能力注册表 ——
 * 而脚手架模板预置了 8 项能力，于是平台部署形态下
 * 任何声明了能力的智能体都会在装配期报「能力未注册」。
 *
 * <p><b>为什么必须走 Spring 容器</b>：直接 {@code new} 出配置类再调方法，
 * 只能证明「那个方法能跑」；证明不了「容器里的那个 Bean 确实走过这条路径」。
 * 本守护只经容器取 Bean。
 */
class PlatformServerCapabilityWiringTest {

    @Test
    @DisplayName("平台服务提供的注册表开箱可用，含全部已实现能力")
    void theServerRegistryIsReadyOutOfTheBox() {
        try (AnnotationConfigApplicationContext context = newContext()) {
            DefaultCapabilityRegistry registry =
                    context.getBean(DefaultCapabilityRegistry.class);

            assertThat(registry.registeredCapabilityIds())
                    .as("平台服务提供的注册表必须含平台已实现的全部能力 —— "
                            + "否则平台部署形态下装配声明了能力的智能体会报「能力未注册」")
                    .containsAll(ImplementedCapabilities.byCapabilityId().keySet());
        }
    }

    @Test
    @DisplayName("平台服务提供的注册表不含尚无实现的能力")
    void theServerRegistryExcludesTheCapabilitiesWithoutImplementation() {
        try (AnnotationConfigApplicationContext context = newContext()) {
            DefaultCapabilityRegistry registry =
                    context.getBean(DefaultCapabilityRegistry.class);

            assertThat(registry.registeredCapabilityIds())
                    .as("尚无实现的能力不得被注册 —— 声明它们应得到诚实的未注册错误")
                    .doesNotContainAnyElementsOf(ImplementedCapabilities.notYetImplementedCapabilityIds());
        }
    }

    /**
     * 启动只装配平台配置的 Spring 容器。
     *
     * @return 容器
     */
    private static AnnotationConfigApplicationContext newContext() {
        return new AnnotationConfigApplicationContext(PlatformServerConfiguration.class);
    }
}
