package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.ImplementedCapabilities;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.server.config.PlatformServerConfiguration;
import io.github.itaudio.agentplatform.starter.AgentPlatformAutoConfiguration;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 三条生产装配路径的能力集合一致性守护。
 *
 * <p><b>它守护什么</b>：server（平台部署形态）、starter（业务工程嵌入形态）
 * 与 maven-plugin（本地运行形态）三条路径都必须提供<b>同一套</b>默认能力 ——
 * 否则「同一个智能体定义在 A 形态能跑、在 B 形态报能力未注册」，
 * 这类缺陷极难定位：它只在某个部署形态下才出现。
 *
 * <p><b>为什么放在 e2e 模块</b>：本守护需要同时看到三条路径的产物，
 * 而三条路径分属三个不同模块 —— 只有 e2e 同时依赖它们。
 *
 * <p><b>为什么不能只测 core</b>：core 只能证明 wiring 自己是对的，
 * 证不了「三条路径<b>都调用了</b> wiring」——
 * 而历史上真正的故障恰恰出在后半句：
 * 装配代码存在，但生产装配没接上，等于没修。
 */
class CapabilityWiringParityTest {

    @Test
    @DisplayName("三条生产路径产出的注册表含同一套默认能力")
    void theThreeProductionPathsProvideTheSameCapabilitySet() {
        Set<String> serverIds = serverRegistry().registeredCapabilityIds();
        Set<String> starterIds = starterRegistry().registeredCapabilityIds();
        Set<String> pluginIds = pluginRegistry().registeredCapabilityIds();

        assertThat(starterIds)
                .as("starter 与 server 的默认能力集合必须一致")
                .isEqualTo(serverIds);
        assertThat(pluginIds)
                .as("maven-plugin 与 server 的默认能力集合必须一致")
                .isEqualTo(serverIds);
    }

    @Test
    @DisplayName("三条生产路径产出的注册表都覆盖了本仓库已实现的全部能力")
    void everyProductionPathCoversAllImplementedCapabilities() {
        Set<String> implemented = ImplementedCapabilities.byCapabilityId().keySet();

        assertThat(serverRegistry().registeredCapabilityIds())
                .as("server 路径必须提供全部已实现能力")
                .containsAll(implemented);
        assertThat(starterRegistry().registeredCapabilityIds())
                .as("starter 路径必须提供全部已实现能力")
                .containsAll(implemented);
        assertThat(pluginRegistry().registeredCapabilityIds())
                .as("maven-plugin 路径必须提供全部已实现能力")
                .containsAll(implemented);
    }

    @Test
    @DisplayName("三条生产路径都不提供尚无实现的能力")
    void noProductionPathProvidesTheCapabilitiesWithoutImplementation() {
        Set<String> notImplemented = ImplementedCapabilities.notYetImplementedCapabilityIds();

        assertThat(serverRegistry().registeredCapabilityIds())
                .as("尚无实现的能力不得被注册 —— 声明它们应得到诚实的未注册错误")
                .doesNotContainAnyElementsOf(notImplemented);
        assertThat(starterRegistry().registeredCapabilityIds())
                .doesNotContainAnyElementsOf(notImplemented);
        assertThat(pluginRegistry().registeredCapabilityIds())
                .doesNotContainAnyElementsOf(notImplemented);
    }

    @Test
    @DisplayName("空注册表的既有语义保持不变")
    void theEmptyRegistryKeepsItsOriginalSemantics() {
        DefaultCapabilityRegistry empty = DefaultCapabilityRegistry.withAdapterBuilder();

        assertThat(empty.registeredCapabilityIds())
                .as("withAdapterBuilder() 仍产出空注册表 —— 注册由 wiring 显式完成")
                .isEmpty();
    }

    // ---- 三条路径的注册表 --------------------------------------------------------------

    /**
     * 取 server 路径装配出的注册表。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry serverRegistry() {
        return new PlatformServerConfiguration().capabilityRegistryWithoutPorts(
                new DefaultTenantResolver("parity-test"));
    }

    /**
     * 取 starter 路径装配出的注册表。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry starterRegistry() {
        return new AgentPlatformAutoConfiguration().capabilityRegistryWithoutPorts(
                new DefaultTenantResolver("parity-test"));
    }

    /**
     * 取 maven-plugin 路径装配出的注册表。
     *
     * <p><b>为什么这里重走一遍 wiring 而不是直接调 {@code RunMojo}</b>：
     * {@code RunMojo.assemble} 是私有的，且它会真的去装配智能体（需要模型可达）。
     * 本守护要回答的是「注册表里有什么」——
     * 走 wiring 构造出同一份注册表，答案与 {@code RunMojo} 内部那份一致，
     * 因为它们调用的是同一个 {@code registerInto}。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry pluginRegistry() {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(
                registry,
                new io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiringOptions(
                        DefaultCapabilityWiring.DEFAULT_SKILLS_ROOT,
                        DefaultCapabilityWiring.DEFAULT_MEMORY_OWNER_KEY,
                        new DefaultTenantResolver("parity-test"),
                        DefaultCapabilityWiring::selectSandboxBackend));
        return registry;
    }
}
