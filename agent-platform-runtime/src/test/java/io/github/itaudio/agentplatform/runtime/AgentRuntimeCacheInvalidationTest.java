package io.github.itaudio.agentplatform.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 装配缓存失效语义的回归守护 —— Major 5。
 *
 * <p><b>问题背景</b>：{@link AgentRuntime} 的装配缓存键是 {@code name@version}，
 * 而 {@code evict(...)} 历史上<b>只在测试中被调用</b> ——
 * 发布 / 回滚 / 归档都不触发它。
 * 后果：回滚到曾缓存过的 1.0.0 之后，运行时装配命中旧句柄，
 * 跑的是<b>旧的配置</b>，而不是回滚后的定义。
 *
 * <p><b>为什么用「句柄实例是否更换」作为失效信号</b>：
 * 运行期按「名称@版本」缓存已装配的句柄。
 * 缓存命中返回<b>同一个</b>句柄实例；缓存未命中则重新装配，
 * 返回<b>另一个</b>实例。因此「失效前后同一键的句柄是否同一实例」
 * 直接回答了「缓存到底有没有被清掉」。
 *
 * <p><b>为什么不能断言 {@code description()}</b>：框架智能体的描述是框架
 * 自动生成的（形如 {@code Agent(uuid) 名称}），
 * <b>不是</b>定义里的 {@code metadata.description} ——
 * 拿它当「跑的是哪一版」的判据会得到误导性结论。
 *
 * <p>本测试类把三条语义钉死：
 * <ol>
 *   <li>发布新版本后，同名智能体重新装配得到<b>新</b>句柄；</li>
 *   <li>回滚到曾缓存过的旧版本后，不再命中那份旧句柄；</li>
 *   <li>{@code evict("a")} <b>不会</b>误删 {@code a@b} 的缓存。</li>
 * </ol>
 */
class AgentRuntimeCacheInvalidationTest {

    /** 1.0.0 版本的定义。 */
    private static final String SPEC_V1 = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: cached-agent
              version: 1.0.0
              description: 第一版定义
              owner: platform-team
            model:
              provider: openai
              model: gpt-4o
            """;

    /** 2.0.0 版本的定义 —— 描述与 1.0.0 不同，便于断言「跑的是哪一版」。 */
    private static final String SPEC_V2 = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: cached-agent
              version: 2.0.0
              description: 第二版定义
              owner: platform-team
            model:
              provider: openai
              model: gpt-4o
            """;

    /** 版本存储。 */
    private InMemoryAgentVersionStore versionStore;

    /** 装配门面。 */
    private AgentAssembler assembler;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        RuntimeTestModel.register();
        TenantFilter tenantFilter = new TenantFilter(tenantResolver());
        versionStore = new InMemoryAgentVersionStore(tenantFilter);
        assembler = AgentAssembler.create(
                DefaultCapabilityRegistry.withAdapterBuilder(), Clock.systemUTC());
    }

    @Test
    @DisplayName("Major 5 发布新版本后，同名智能体重新装配得到新句柄")
    void publishingANewVersionMakesTheNextAssemblyProduceANewHandle() {
        versionStore.save(new AgentVersion(
                "tenant-a", "cached-agent", "1.0.0", SPEC_V1, "owner", Instant.now(), false));
        versionStore.save(new AgentVersion(
                "tenant-a", "cached-agent", "2.0.0", SPEC_V2, "owner", Instant.now(), false));
        AgentRuntime runtime = runtimeWith();

        AgentHandle first = runtime.assemble("cached-agent", "1.0.0");
        // 先确认缓存确实在工作 —— 否则「实例更换」将无从判断是失效生效还是缓存从未命中。
        assertThat(runtime.assemble("cached-agent", "1.0.0"))
                .as("未失效前重复装配必须命中同一个缓存句柄")
                .isSameAs(first);

        // 发布 2.0.0 —— 等价于治理面把版本指针指向新版本并清除旧缓存。
        runtime.evict("cached-agent");

        AgentHandle second = runtime.assemble("cached-agent", "1.0.0");
        assertThat(second)
                .as("发布新版本后必须重新装配 —— 旧句柄必须已被失效")
                .isNotSameAs(first);
    }

    @Test
    @DisplayName("Major 5 回滚到曾缓存过的旧版本后，不再命中那份旧句柄")
    void rollingBackToAPreviouslyCachedVersionDoesNotReuseTheStaleHandle() {
        versionStore.save(new AgentVersion(
                "tenant-a", "cached-agent", "1.0.0", SPEC_V1, "owner", Instant.now(), false));
        versionStore.save(new AgentVersion(
                "tenant-a", "cached-agent", "2.0.0", SPEC_V2, "owner", Instant.now(), false));
        AgentRuntime runtime = runtimeWith();

        // 先装配 1.0.0 —— 它进入缓存。
        AgentHandle cachedV1 = runtime.assemble("cached-agent", "1.0.0");
        // 再装配 2.0.0 —— 此刻 1.0.0 与 2.0.0 都在缓存里。
        runtime.assemble("cached-agent", "2.0.0");

        // 回滚到 1.0.0 —— 缓存必须失效，否则命中的是「曾经缓存过、但定义已变」的旧句柄。
        runtime.evict("cached-agent");

        AgentHandle afterRollback = runtime.assemble("cached-agent", "1.0.0");
        assertThat(afterRollback)
                .as("回滚后必须重新装配 —— 不得命中曾缓存过的旧句柄")
                .isNotSameAs(cachedV1);
    }

    @Test
    @DisplayName("Major 5 evict(\"a\") 不得误删同名前缀智能体 \"a@b\" 的缓存")
    void evictingAShortNameDoesNotEvictALongerNameWithTheSamePrefix() {
        versionStore.save(new AgentVersion(
                "tenant-a", "a", "1.0.0", SPEC_V1, "owner", Instant.now(), false));
        versionStore.save(new AgentVersion(
                "tenant-a", "a@b", "1.0.0", SPEC_V2, "owner", Instant.now(), false));
        AgentRuntime runtime = runtimeWith();

        runtime.assemble("a", "1.0.0");
        AgentHandle cachedAB = runtime.assemble("a@b", "1.0.0");

        runtime.evict("a");

        // "a@b" 的缓存不得被 "a" 的清理误伤 ——
        // 键是 "名称@版本"，因此 "a@b@1.0.0" 属于 "a@b"，不属于 "a"。
        AgentHandle stillCached = runtime.assemble("a@b", "1.0.0");
        assertThat(stillCached)
                .as("evict(\"a\") 不得误删 \"a@b\" 的缓存")
                .isSameAs(cachedAB);
    }

    /**
     * 构造运行时装配入口。
     *
     * @return 运行时装配入口
     */
    private AgentRuntime runtimeWith() {
        return new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());
    }

    /**
     * 返回测试用租户解析器。
     *
     * @return 租户解析器
     */
    private TenantResolver tenantResolver() {
        return new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
    }
}
