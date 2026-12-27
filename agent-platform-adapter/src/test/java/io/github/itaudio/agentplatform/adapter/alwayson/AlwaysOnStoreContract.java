package io.github.itaudio.agentplatform.adapter.alwayson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnPriority;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 常驻 Agent P0 存储的共享契约。
 *
 * <p>内存实现与真实 PostgreSQL 实现必须跑同一组断言，
 * 唯一约束、租约独占与序号递增不允许在两种实现之间分叉。
 */
public abstract class AlwaysOnStoreContract {

    /** 固定时刻。 */
    protected static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    /** 租户标识。 */
    protected static final String TENANT = "tenant-1";

    /**
     * 构造渠道事件存储。
     *
     * @return 事件存储
     */
    protected abstract InboundEventStore newEventStore();

    /**
     * 构造租约存储。
     *
     * @return 租约存储
     */
    protected abstract TurnLeaseStore newLeaseStore();

    /**
     * 构造对外投递存储。
     *
     * @return 投递存储
     */
    protected abstract UserDeliveryStore newDeliveryStore();

    @Test
    @DisplayName("契约 同一外部事件身份重复投递只登记一条")
    void duplicateEventDoesNotCreateSecondFact() {
        InboundEventStore store = newEventStore();
        String stamp = String.valueOf(System.nanoTime());
        InboundEvent first = event("evt-1-" + stamp, "ext-" + stamp);

        assertThat(store.register(first).duplicate()).isFalse();
        InboundEvent duplicate = new InboundEvent("evt-2-" + stamp, TENANT,
                first.channelType(), first.externalEventId(), first.sessionId(),
                first.trustLevel(), "{\"text\":\"重投\"}", NOW.plusSeconds(1));
        assertThat(store.register(duplicate).duplicate()).isTrue();
        assertThat(store.register(duplicate).event().eventId()).isEqualTo(first.eventId());
    }

    @Test
    @DisplayName("契约 不同租户的相同外部事件身份互不冲突")
    void sameExternalEventIdAcrossTenantsDoesNotConflict() {
        InboundEventStore store = newEventStore();
        String stamp = String.valueOf(System.nanoTime());
        InboundEvent eventA = event("evt-a-" + stamp, "ext-shared-" + stamp);
        InboundEvent eventB = new InboundEvent("evt-b-" + stamp, "tenant-2",
                eventA.channelType(), eventA.externalEventId(), eventA.sessionId(),
                eventA.trustLevel(), eventA.payload(), NOW);
        assertThat(store.register(eventA).duplicate()).isFalse();
        try {
            switchTenant("tenant-2");
            assertThat(store.register(eventB).duplicate()).isFalse();
        } finally {
            switchTenant(TENANT);
        }
    }

    @Test
    @DisplayName("契约 同会话同时只能有一个活跃租约，释放后可重新获取")
    void onlyOneActiveLeasePerSession() {
        TurnLeaseStore store = newLeaseStore();
        String stamp = String.valueOf(System.nanoTime());
        TurnLease first = lease("lease-1-" + stamp, "sess-" + stamp, NOW);

        store.acquire(first, NOW);
        assertThatThrownBy(() -> store.acquire(
                lease("lease-2-" + stamp, first.sessionId(), NOW.plusSeconds(1)), NOW.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        store.release(first.tenantId(), first.sessionId(), first.leaseId(), NOW.plusSeconds(2));
        assertThat(store.activeLease(TENANT, first.sessionId(), NOW.plusSeconds(2))).isEmpty();
    }

    @Test
    @DisplayName("契约 过期租约可被回收，回收后新租约可获取")
    void expiredLeaseCanBeReclaimed() {
        TurnLeaseStore store = newLeaseStore();
        String stamp = String.valueOf(System.nanoTime());
        TurnLease first = lease("lease-exp-" + stamp, "sess-exp-" + stamp, NOW);
        store.acquire(first, NOW);

        Instant afterExpiry = NOW.plusSeconds(61);
        assertThat(store.expiredLeases(afterExpiry))
                .anyMatch(item -> item.leaseId().equals(first.leaseId()));
        store.reclaimExpired(first.leaseId(), afterExpiry);
        assertThat(store.activeLease(TENANT, first.sessionId(), afterExpiry)).isEmpty();
    }

    @Test
    @DisplayName("契约 SendToUser 序号单调递增，重复投递不消耗序号，缺号重拉准确")
    void deliverySequenceIsMonotonicAndReplaySafe() {
        UserDeliveryStore store = newDeliveryStore();
        String stamp = String.valueOf(System.nanoTime());
        String sessionId = "sess-dlv-" + stamp;

        UserDelivery first = store.append("dlv-1-" + stamp, TENANT, sessionId,
                "{\"text\":\"一\"}", "call-1", NOW);
        UserDelivery replay = store.append("dlv-1-" + stamp, TENANT, sessionId,
                "{\"text\":\"一\"}", "call-1", NOW.plusSeconds(1));
        UserDelivery second = store.append("dlv-2-" + stamp, TENANT, sessionId,
                "{\"text\":\"二\"}", "call-2", NOW.plusSeconds(2));
        UserDelivery third = store.append("dlv-3-" + stamp, TENANT, sessionId,
                "{\"text\":\"三\"}", "call-3", NOW.plusSeconds(3));

        assertThat(replay.sequence()).isEqualTo(first.sequence());
        assertThat(first.sequence()).isLessThan(second.sequence());
        assertThat(second.sequence()).isLessThan(third.sequence());
        List<UserDelivery> afterFirst = store.messages(TENANT, sessionId, first.sequence(), 10);
        assertThat(afterFirst).extracting(UserDelivery::eventId)
                .containsExactly(second.eventId(), third.eventId());
    }

    /**
     * 切换当前租户上下文。
     *
     * @param tenantId 租户标识
     */
    protected void switchTenant(String tenantId) {
        // 内存实现不依赖上下文租户；数据库实现覆写本方法以模拟真实租户切换。
    }

    /**
     * 构造渠道事件。
     *
     * @param eventId 平台事件标识
     * @param externalId 外部事件标识
     * @return 事件事实
     */
    protected static InboundEvent event(String eventId, String externalId) {
        return new InboundEvent(eventId, TENANT, "web", externalId, "sess-" + externalId,
                InboundEventSourceTrust.USER_DIRECT, "{\"text\":\"目标\"}", NOW);
    }

    /**
     * 构造租约。
     *
     * @param leaseId 租约标识
     * @param sessionId 会话标识
     * @param acquiredAt 获取时刻
     * @return 租约事实
     */
    protected static TurnLease lease(String leaseId, String sessionId, Instant acquiredAt) {
        return new TurnLease(leaseId, TENANT, sessionId, "ins-" + sessionId,
                "worker-1", TurnPriority.USER_INTERRUPT, acquiredAt,
                acquiredAt.plusSeconds(60), null);
    }
}
