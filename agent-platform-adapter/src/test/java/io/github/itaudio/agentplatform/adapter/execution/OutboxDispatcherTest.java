package io.github.itaudio.agentplatform.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryOutboxStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 发件箱的规则守卫。
 *
 * <p>守的是两件事：<b>不丢</b>（失败的事件仍在待发送）与
 * <b>不重</b>（已发送的不再被取出）。
 */
class OutboxDispatcherTest {

    /** 固定时钟。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    @Test
    @DisplayName("投递成功后不再被取出")
    void sentEventIsNotDispatchedAgain() {
        InMemoryOutboxStore store = new InMemoryOutboxStore("tenant-1");
        store.append(event("evt-1"));
        OutboxDispatcher dispatcher = new OutboxDispatcher(store, CLOCK);
        List<String> published = new ArrayList<>();

        OutboxDispatcher.DispatchReport report = dispatcher.dispatch(
                event -> published.add(event.eventId()), 10);

        assertThat(report.sent()).isEqualTo(1);
        assertThat(report.allSent()).isTrue();
        assertThat(published).containsExactly("evt-1");
        assertThat(store.pending(10)).as("已发送不再取出").isEmpty();
    }

    @Test
    @DisplayName("投递失败不丢事件且计次")
    void failedEventStaysPendingAndCounts() {
        InMemoryOutboxStore store = new InMemoryOutboxStore("tenant-1");
        store.append(event("evt-1"));
        OutboxDispatcher dispatcher = new OutboxDispatcher(store, CLOCK);

        OutboxDispatcher.DispatchReport report = dispatcher.dispatch(
                event -> {
                    throw new IllegalStateException("MQ 不可用");
                }, 10);

        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.allSent()).isFalse();
        List<OutboxEvent> pending = store.pending(10);
        assertThat(pending).as("失败事件必须仍在待发送集合").hasSize(1);
        assertThat(pending.get(0).attempt()).as("尝试次数递增").isEqualTo(1);
        assertThat(pending.get(0).status()).isEqualTo(OutboxStatus.PENDING);
    }

    @Test
    @DisplayName("失败后下一轮仍可投递成功")
    void failedEventCanBeDispatchedLater() {
        InMemoryOutboxStore store = new InMemoryOutboxStore("tenant-1");
        store.append(event("evt-1"));
        OutboxDispatcher dispatcher = new OutboxDispatcher(store, CLOCK);

        dispatcher.dispatch(event -> {
            throw new IllegalStateException("MQ 不可用");
        }, 10);
        OutboxDispatcher.DispatchReport second = dispatcher.dispatch(event -> { }, 10);

        assertThat(second.sent()).isEqualTo(1);
        assertThat(store.pending(10)).isEmpty();
    }

    @Test
    @DisplayName("重复事件标识被拒绝")
    void duplicateEventIdIsRejected() {
        InMemoryOutboxStore store = new InMemoryOutboxStore("tenant-1");
        store.append(event("evt-1"));

        assertThatThrownBy(() -> store.append(event("evt-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("重复");
    }

    @Test
    @DisplayName("已发送事件必须有发送时刻")
    void sentEventRequiresSentAt() {
        assertThatThrownBy(() -> new OutboxEvent(
                "evt-1", "tenant-1", "instruction", "ins-1", "completed", "{}",
                OutboxStatus.SENT, 1, Instant.parse("2026-12-14T00:00:00Z"), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("发送时刻");
    }

    /**
     * 构造一条待发送事件。
     *
     * @param eventId 事件标识
     * @return 事件
     */
    private static OutboxEvent event(String eventId) {
        return new OutboxEvent(
                eventId, "tenant-1", "instruction", "ins-1", "instruction-completed", "{}",
                OutboxStatus.PENDING, 0, Instant.parse("2026-12-14T00:00:00Z"), null);
    }
}
