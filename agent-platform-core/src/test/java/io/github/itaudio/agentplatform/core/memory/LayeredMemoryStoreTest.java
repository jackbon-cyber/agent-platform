package io.github.itaudio.agentplatform.core.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Profile / Log / Notes 分层记忆单元测试 —— P2-1 记忆层级。
 */
class LayeredMemoryStoreTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    @Test
    @DisplayName("happy path：Profile 常驻、近期 Log 召回、Notes 过期自动失效")
    void recallRespectsLayerLifetimes() {
        MutableClock clock = new MutableClock(NOW);
        LayeredMemoryStore store = new LayeredMemoryStore(clock);
        store.put("ten-1", "sess-1", LayeredMemoryStore.PROFILE, "tone", "简洁");
        store.put("ten-1", "sess-1", LayeredMemoryStore.LOG, "old-event", "10天前", 1L);
        store.put("ten-1", "sess-1", LayeredMemoryStore.LOG, "recent-event", "今天", null);
        store.put("ten-1", "sess-1", LayeredMemoryStore.NOTES, "tmp", "临时", 60L);

        clock.advanceSeconds(2);

        assertThat(store.recallForContext("ten-1", "sess-1", 7))
                .extracting(LayeredMemoryStore.LayeredEntry::key)
                .as("TTL=1s 的旧 Log 已过期；Profile/近期 Log/Notes 召回")
                .containsExactlyInAnyOrder("tone", "recent-event", "tmp");

        clock.advanceSeconds(59);

        assertThat(store.recallForContext("ten-1", "sess-1", 7))
                .extracting(LayeredMemoryStore.LayeredEntry::key)
                .containsExactlyInAnyOrder("tone", "recent-event");
        assertThat(store.toMemoryRecords("ten-1", "sess-1")).hasSize(2);
    }

    @Test
    @DisplayName("failure path：未知层级或不合法 TTL 被拒绝")
    void invalidLayerOrTtlIsRejected() {
        LayeredMemoryStore store = new LayeredMemoryStore(Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> store.put("ten-1", "sess-1", "UNKNOWN", "k", "v", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.put(
                "ten-1", "sess-1", LayeredMemoryStore.NOTES, "k", "v", -1L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 可推进时钟。 */
    private static final class MutableClock extends Clock {

        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
