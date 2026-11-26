package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 「当前生效版本」指针的跨租户隔离守护 —— 9.2 / 9.3。
 *
 * <p><b>为什么这条测试必须断言被测对象本身</b>：
 * 指针是<b>服务内部</b>的状态，它的存在只体现在
 * {@link AgentRegistryService#currentVersion(String)}、
 * {@link AgentRegistryService#isVisibleTo(String, String, String)}、
 * {@link AgentRegistryService#visibleAgents(String)} 这几个出口上。
 * 若只断言底层存储（版本表、共享表），指针串味这类缺陷<b>照样逃逸</b> ——
 * 存储层本来就是按租户隔离的，串味的恰恰是存储层之外的那张指针表。
 *
 * <p><b>曾经的缺陷</b>：指针表只按智能体名分键（缺租户维度），
 * 于是租户 B 发布同名智能体会改掉租户 A 的生效版本指针，
 * 租户 A 的 {@code currentVersion()} 由「查得到自己的版本」变成「查不到」。
 *
 * <p><b>断言口径</b>：租户 A 与租户 B 持有<b>同名</b>智能体，
 * 各自的 publish / archive / rollback 之后，
 * A 的生效版本<b>必须仍然是 A 自己的版本</b>，且 B 的操作对 A 不可见。
 */
class CurrentVersionPointerTenantIsolationTest {

    /** 可变租户解析器 —— 用于在测试中切换「当前上下文」。 */
    private MutableTenantResolver tenantResolver;

    /** 租户过滤守卫。 */
    private TenantFilter tenantFilter;

    /** 注册中心服务。 */
    private AgentRegistryService registryService;

    /** 指针存储 —— 与注册中心共享同一份。 */
    private CurrentVersionPointer pointer;

    /**
     * 构造测试夹具。
     */
    @BeforeEach
    void setUp() {
        tenantResolver = new MutableTenantResolver("tenant-a");
        tenantFilter = new TenantFilter(tenantResolver);
        AuditService auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        pointer = new InMemoryCurrentVersionPointer(tenantFilter);
        registryService = new AgentRegistryService(
                new InMemoryAgentDefinitionStore(tenantFilter),
                new InMemoryAgentVersionStore(tenantFilter),
                new InMemoryAgentShareStore(tenantFilter),
                tenantFilter, auditService, Clock.systemUTC(), pointer);
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：租户 B 发布不夺走租户 A 的生效版本指针")
    void anotherTenantPublishingTheSameNameDoesNotStealTheCurrentVersionPointer() {
        // 租户 A 发布自己的智能体。
        registryService.publish("shared-name", "1.0.0", "spec: a", "owner-a", "owner-a");

        // 切到租户 B，发布<b>同名</b>智能体。
        tenantResolver.current = "tenant-b";
        registryService.publish("shared-name", "9.9.9", "spec: b", "owner-b", "owner-b");

        // 切回租户 A —— A 的生效版本必须仍然是 A 自己的版本。
        tenantResolver.current = "tenant-a";

        Optional<AgentVersion> current = registryService.currentVersion("shared-name");
        assertThat(current)
                .as("租户 B 的发布不得让租户 A 的生效版本消失")
                .isPresent();
        assertThat(current.orElseThrow().version())
                .as("租户 A 的生效版本必须是 A 自己的版本")
                .isEqualTo("1.0.0");
        assertThat(current.orElseThrow().tenantId())
                .isEqualTo("tenant-a");
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：租户 B 归档不清空租户 A 的生效版本指针")
    void anotherTenantArchivingDoesNotClearTheCurrentVersionPointer() {
        registryService.publish("shared-name", "1.0.0", "spec: a", "owner-a", "owner-a");

        tenantResolver.current = "tenant-b";
        registryService.publish("shared-name", "2.0.0", "spec: b", "owner-b", "owner-b");
        registryService.archive("shared-name", "2.0.0", "owner-b");

        tenantResolver.current = "tenant-a";

        assertThat(registryService.currentVersion("shared-name"))
                .as("租户 B 的归档不得清空租户 A 的生效版本指针")
                .isPresent();
        assertThat(registryService.currentVersion("shared-name").orElseThrow().version())
                .isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：租户 B 回滚不改动租户 A 的生效版本指针")
    void anotherTenantRollingBackDoesNotMoveTheCurrentVersionPointer() {
        registryService.publish("shared-name", "1.0.0", "spec: a", "owner-a", "owner-a");
        registryService.publish("shared-name", "1.1.0", "spec: a2", "owner-a", "owner-a");

        tenantResolver.current = "tenant-b";
        registryService.publish("shared-name", "2.0.0", "spec: b", "owner-b", "owner-b");
        registryService.publish("shared-name", "2.1.0", "spec: b2", "owner-b", "owner-b");
        registryService.rollback("shared-name", "2.0.0", "owner-b");

        tenantResolver.current = "tenant-a";

        assertThat(registryService.currentVersion("shared-name"))
                .as("租户 B 的回滚不得改动租户 A 的生效版本指针")
                .isPresent();
        assertThat(registryService.currentVersion("shared-name").orElseThrow().version())
                .as("租户 A 的生效版本仍由 A 自己的发布/回滚决定")
                .isEqualTo("1.1.0");
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：可见范围互不串味")
    void visibilityIsNotCrossedBetweenTenants() {
        registryService.publish("shared-name", "1.0.0", "spec: a", "owner-a", "owner-a");
        registryService.share("shared-name", "1.0.0", "peer-a", "owner-a");

        tenantResolver.current = "tenant-b";
        registryService.publish("shared-name", "2.0.0", "spec: b", "owner-b", "owner-b");
        registryService.share("shared-name", "2.0.0", "peer-b", "owner-b");

        // 租户 B 的共享不得让 B 的被授权主体在租户 A 下可见。
        tenantResolver.current = "tenant-a";
        assertThat(registryService.isVisibleTo("shared-name", null, "peer-b"))
                .as("租户 B 的共享授权不得在租户 A 下生效")
                .isFalse();
        assertThat(registryService.isVisibleTo("shared-name", null, "peer-a"))
                .as("租户 A 自己的共享授权仍然有效")
                .isTrue();

        // 反向：租户 A 的共享不得让 A 的被授权主体在租户 B 下可见。
        tenantResolver.current = "tenant-b";
        assertThat(registryService.isVisibleTo("shared-name", null, "peer-a"))
                .as("租户 A 的共享授权不得在租户 B 下生效")
                .isFalse();
        assertThat(registryService.isVisibleTo("shared-name", null, "peer-b"))
                .isTrue();
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：可见智能体列表互不串味")
    void visibleAgentListsAreNotCrossedBetweenTenants() {
        registryService.publish("agent-a-only", "1.0.0", "spec: a", "owner-a", "owner-a");

        tenantResolver.current = "tenant-b";
        registryService.publish("agent-b-only", "1.0.0", "spec: b", "owner-b", "owner-b");

        tenantResolver.current = "tenant-a";
        List<String> visibleForA = registryService.visibleAgents("owner-a");
        assertThat(visibleForA)
                .as("租户 A 只能看到自己的智能体")
                .containsExactly("agent-a-only");

        tenantResolver.current = "tenant-b";
        List<String> visibleForB = registryService.visibleAgents("owner-b");
        assertThat(visibleForB)
                .as("租户 B 只能看到自己的智能体")
                .containsExactly("agent-b-only");
    }

    @Test
    @DisplayName("9.2 跨租户同名智能体：版本列表互不串味")
    void versionListsAreNotCrossedBetweenTenants() {
        registryService.publish("shared-name", "1.0.0", "spec: a", "owner-a", "owner-a");

        tenantResolver.current = "tenant-b";
        registryService.publish("shared-name", "2.0.0", "spec: b", "owner-b", "owner-b");

        tenantResolver.current = "tenant-a";
        assertThat(registryService.versions("shared-name"))
                .as("租户 A 的版本列表不含租户 B 的版本")
                .extracting(AgentVersion::version)
                .containsExactly("1.0.0");

        tenantResolver.current = "tenant-b";
        assertThat(registryService.versions("shared-name"))
                .as("租户 B 的版本列表不含租户 A 的版本")
                .extracting(AgentVersion::version)
                .containsExactly("2.0.0");
    }

    @Test
    @DisplayName("9.2 指针存储本身按租户隔离")
    void thePointerStoreItselfIsTenantScoped() {
        pointer.set("agent", "1.0.0");

        tenantResolver.current = "tenant-b";
        assertThat(pointer.get("agent"))
                .as("租户 B 读不到租户 A 的指针")
                .isEmpty();

        pointer.set("agent", "2.0.0");
        assertThat(pointer.get("agent"))
                .as("租户 B 写的是自己的指针")
                .contains("2.0.0");

        tenantResolver.current = "tenant-a";
        assertThat(pointer.get("agent"))
                .as("租户 A 的指针未被租户 B 覆盖")
                .contains("1.0.0");

        pointer.remove("agent");
        assertThat(pointer.get("agent"))
                .as("清除指针不影响其它租户")
                .isEmpty();

        tenantResolver.current = "tenant-b";
        assertThat(pointer.get("agent"))
                .as("租户 B 的指针不受租户 A 清除动作影响")
                .contains("2.0.0");
    }

    @Test
    @DisplayName("9.2 指针存储的方法签名不含租户参数")
    void thePointerContractHasNoTenantParameter() {
        for (java.lang.reflect.Method method : CurrentVersionPointer.class.getDeclaredMethods()) {
            for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                assertThat(parameter.getName())
                        .as("%s#%s 不得暴露租户参数 —— 租户过滤必须强制注入",
                                CurrentVersionPointer.class.getSimpleName(), method.getName())
                        .isNotEqualTo("tenantId");
            }
        }
    }

    /**
     * 可变租户解析器 —— 用于在测试中切换「当前上下文」。
     */
    private static final class MutableTenantResolver implements TenantResolver {

        /** 当前租户标识。 */
        private String current;

        /**
         * 构造解析器。
         *
         * @param current 初始租户标识
         */
        MutableTenantResolver(String current) {
            this.current = current;
        }

        @Override
        public String currentTenant() {
            return current;
        }
    }
}
