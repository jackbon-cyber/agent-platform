package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.server.config.PlatformServerConfiguration;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * <b>生产装配</b>下的句柄缓存失效联动 —— Major 5 的关键缺口。
 *
 * <p><b>本测试防的是哪类缺陷</b>：Major 5 的修复包含三块 ——
 * {@code AgentHandleCache} 端口、{@code AgentRegistryService} 里的
 * {@code handleCache.evict(...)} 调用、以及 {@code AgentRuntime} 的精确匹配实现。
 * 但若<b>生产装配</b>（{@link PlatformServerConfiguration}）
 * 没有把运行期实现接进注册中心服务，那么前两块就是<b>死代码</b>：
 * 「治理面是唯一发布入口，无人调用」的原问题<b>原样保留</b>。
 *
 * <p><b>为什么必须走 Spring 容器</b>：直接 {@code new} 出注册中心服务再手工塞一个
 * 缓存替身，只能证明「构造器能收下这个参数」，
 * 证明不了「生产装配真的接上了」——
 * 后者恰恰是这轮审查指出的原问题。
 * 所以本测试<b>只经容器</b>取得 Bean。
 *
 * <p><b>为什么用「句柄实例是否更换」作为失效信号</b>：
 * 运行期按「名称@版本」缓存已装配的句柄。缓存命中返回<b>同一个</b>实例，
 * 缓存未命中则重新装配、返回<b>另一个</b>实例。
 * 因此「发布前后同一键的句柄是否同一实例」直接回答了
 * 「失效通知有没有真的到达运行期」——
 * 比断言描述文本更直接，也不依赖框架侧的行为。
 *
 * <p><b>为什么用纯 SPI 替身而不是框架模型</b>：本模块<b>禁止</b>出现
 * {@code io.agentscope} 类型（见本模块 pom 的 {@code bannedDependencies}）。
 * 装配门面在拿到<b>非框架</b>构建器时会产出「不可用」句柄而非抛异常，
 * 因此这里用纯 SPI 替身即可完成装配 ——
 * 既不越界，又足以证明「缓存失效后重新装配」。
 */
class PlatformServerCacheWiringTest {

    /**
     * 容器里的注册中心服务拿到的失效出口，<b>就是</b>运行期实现本身。
     *
     * <p><b>为什么断言「同一个实例」而不是「某个实现」</b>：
     * 若容器里存在两个 {@link AgentRuntime}（一个真的持有缓存，
     * 一个只是代理），失效通知会打在错误的实例上 ——
     * 断言类型相同但实例不同，同样是「接上了但没生效」。
     */
    @Test
    @DisplayName("Major 5 生产装配必须把运行期实现接成注册中心的句柄缓存失效出口")
    void handleCacheBeanIsTheRuntimeItself() {
        try (AnnotationConfigApplicationContext context = newContext()) {
            AgentHandleCache handleCache = context.getBean(AgentHandleCache.class);
            AgentRuntime runtime = context.getBean(AgentRuntime.class);

            assertThat(handleCache)
                    .as("注册中心的失效出口必须就是持有句柄缓存的那个运行期实例")
                    .isSameAs(runtime);
        }
    }

    /**
     * 经治理面发布新版本后，运行期同一键的句柄必须被<b>重新装配</b>。
     *
     * <p><b>为什么这是端到端</b>：本断言串起整条链路 ——
     * 「发布（治理面） → 失效通知 → 运行期缓存被清 → 重新装配」。
     * 任何一环断开，断言都会失败：
     * <ul>
     *   <li>装配没接上 → 缓存未清 → 仍是同一个旧句柄；</li>
     *   <li>失效通知没发 → 同上；</li>
     *   <li>失效匹配过宽或过窄 → 同上。</li>
     * </ul>
     */
    @Test
    @DisplayName("Major 5 经治理面发布新版本后，运行期缓存被清、句柄重新装配")
    void publishingThroughTheRegistryEvictsTheRuntimeCache() {
        try (AnnotationConfigApplicationContext context = newContext()) {
            AgentRegistryService registryService = context.getBean(AgentRegistryService.class);
            AgentRuntime runtime = context.getBean(AgentRuntime.class);

            registryService.publish("wired-agent", "1.0.0", spec("1.0.0"), "owner", "owner");
            AgentHandle before = runtime.assemble("wired-agent", "1.0.0");

            // 缓存命中 —— 同一实例。这证明「缓存确实在工作」，
            // 否则后面的「实例更换」就无从判断是失效生效还是缓存从未命中。
            assertThat(runtime.assemble("wired-agent", "1.0.0"))
                    .as("未发布前重复装配必须命中同一个缓存句柄")
                    .isSameAs(before);

            registryService.publish("wired-agent", "2.0.0", spec("2.0.0"), "owner", "owner");

            AgentHandle after = runtime.assemble("wired-agent", "1.0.0");
            assertThat(after)
                    .as("发布后同一键的句柄必须被重新装配 —— 旧句柄必须已被失效")
                    .isNotSameAs(before);
        }
    }

    /**
     * 回滚后，运行期必须重新装配而不是命中「曾经缓存过」的旧句柄。
     *
     * <p><b>为什么单独一条</b>：回滚是最容易暴露问题的场景 ——
     * 回滚到的版本<b>曾经</b>被缓存过，若失效通知没生效，
     * 命中的正是那份「内容已过时」的旧句柄。
     */
    @Test
    @DisplayName("Major 5 经治理面回滚后，运行期不再命中曾缓存过的旧句柄")
    void rollingBackThroughTheRegistryEvictsTheRuntimeCache() {
        try (AnnotationConfigApplicationContext context = newContext()) {
            AgentRegistryService registryService = context.getBean(AgentRegistryService.class);
            AgentRuntime runtime = context.getBean(AgentRuntime.class);

            registryService.publish("rolled-agent", "1.0.0", spec("1.0.0"), "owner", "owner");
            registryService.publish("rolled-agent", "2.0.0", spec("2.0.0"), "owner", "owner");
            // 两个版本都进缓存 —— 回滚到 1.0.0 时若未失效，命中的是旧句柄。
            AgentHandle before = runtime.assemble("rolled-agent", "1.0.0");

            registryService.rollback("rolled-agent", "1.0.0", "ops");

            AgentHandle afterRollback = runtime.assemble("rolled-agent", "1.0.0");
            assertThat(afterRollback)
                    .as("回滚后必须重新装配 —— 不得命中曾缓存过的旧句柄")
                    .isNotSameAs(before);
        }
    }

    /**
     * 构造只装配平台服务的 Spring 容器。
     *
     * <p><b>为什么要替换能力注册表</b>：默认的
     * {@link DefaultCapabilityRegistry#withAdapterBuilder()} 会用框架构建器，
     * 框架在装配期就要解析模型标识 —— 那会把框架类型与模型替身引入本测试。
     * 这里改用<b>纯 SPI</b> 构建器替身，框架类型完全不出现。
     *
     * <p><b>为什么用「覆盖同名 Bean」而不是「新增一个」</b>：
     * 容器里若同时存在两个 {@link DefaultCapabilityRegistry}，
     * 按类型注入会变成 {@code NoUniqueBeanDefinitionException}。
     * 因此这里以<b>同一个 Bean 名</b>注册，实现「替换而非新增」。
     *
     * @return 容器
     */
    private static AnnotationConfigApplicationContext newContext() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(
                "capabilityRegistry",
                DefaultCapabilityRegistry.class,
                () -> new DefaultCapabilityRegistry(SpiBuilderStub::new));
        context.register(PlatformServerConfiguration.class);
        context.refresh();
        return context;
    }

    /**
     * 构造一份智能体定义。
     *
     * @param version 版本号
     * @return 定义文本
     */
    private static String spec(String version) {
        return """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: spec-agent
                  version: %s
                  description: 第%s版定义
                  owner: platform-team
                model:
                  provider: openai
                  model: gpt-4o
                """.formatted(version, "1.0.0".equals(version) ? "一" : "二");
    }

    /**
     * 纯 SPI 构建器替身 —— 不含任何框架类型。
     *
     * <p><b>为什么需要它</b>：装配门面在拿到非框架构建器时产出「不可用」句柄，
     * 但<b>每次装配都产出一个新句柄实例</b> ——
     * 这正是「缓存命中返回同一实例、缓存未命中返回新实例」的判定依据。
     */
    private static final class SpiBuilderStub implements AgentBuilder {

        /** 构建出的智能体名称。 */
        private String name;

        /** 写入的系统提示词。 */
        private String sysPrompt;

        /** 写入的模型标识。 */
        private String model;

        /** 登记的工具名。 */
        private final java.util.List<String> toolIds = new java.util.ArrayList<>();

        @Override
        public AgentBuilder name(String name) {
            this.name = name;
            return this;
        }

        @Override
        public AgentBuilder sysPrompt(String sysPrompt) {
            this.sysPrompt = sysPrompt;
            return this;
        }

        @Override
        public AgentBuilder model(String model) {
            this.model = model;
            return this;
        }

        @Override
        public AgentBuilder tool(String toolId, CapabilityConfig config) {
            toolIds.add(toolId);
            return this;
        }

        /** 返回构建出的名称。 */
        String builtName() {
            return name;
        }

        /** 返回写入的模型标识。 */
        String builtModel() {
            return model;
        }

        /** 返回写入的系统提示词。 */
        String builtSysPrompt() {
            return sysPrompt;
        }
    }
}
