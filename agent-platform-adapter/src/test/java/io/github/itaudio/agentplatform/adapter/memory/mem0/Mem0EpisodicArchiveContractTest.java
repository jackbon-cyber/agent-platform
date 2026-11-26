package io.github.itaudio.agentplatform.adapter.memory.mem0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0EpisodicStore.Mem0Client;
import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * mem0 适配器的归档查询<b>契约级</b>语义守护。
 *
 * <p><b>关键点：变量声明为接口类型</b> —— {@link EpisodicStore}，
 * 而不是 {@link Mem0EpisodicStore}。
 * 审查指出 mem0 这一份实现「{@code topK} 从未被用于截断」，
 * 而其余三份实现都遵守 —— 只有把变量声明为接口类型，
 * 这个测试才守得住「{@code EpisodicStore.archived} 的 topK 契约」，
 * 而不是只守住某个具体实现。
 */
class Mem0EpisodicArchiveContractTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    /** 记录收到的调用、并返回预置响应的假客户端。 */
    private static final class FakeMem0Client implements Mem0Client {

        private final List<ListCall> listCalls = new ArrayList<>();
        private List<MemoryEntry> entries = List.of();

        @Override
        public void add(AddRequest request) {
            // 本测试不写场景
        }

        @Override
        public List<MemoryEntry> search(String query, int topK, String tenantId, String ownerKey) {
            return entries;
        }

        @Override
        public List<MemoryEntry> list(String tenantId, String ownerKey) {
            listCalls.add(new ListCall(tenantId, ownerKey, -1));
            return entries;
        }

        @Override
        public List<MemoryEntry> list(String tenantId, String ownerKey, int topK) {
            listCalls.add(new ListCall(tenantId, ownerKey, topK));
            return entries;
        }

        @Override
        public boolean archive(String id, String tenantId, String ownerKey) {
            return true;
        }
    }

    /** 列表调用记录。 */
    private record ListCall(String tenantId, String ownerKey, int topK) {
    }

    @Test
    @DisplayName("5.3 mem0 的归档查询尊重 topK —— 多条归档记录时只返回指定条数")
    void mem0ArchiveRespectsTopK() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(
                archivedEntry("e-1", "2026-11-10T00:00:00Z"),
                archivedEntry("e-2", "2026-11-10T01:00:00Z"),
                archivedEntry("e-3", "2026-11-10T02:00:00Z"),
                archivedEntry("e-4", "2026-11-10T03:00:00Z"),
                archivedEntry("e-5", "2026-11-10T04:00:00Z"));

        // 变量声明为接口类型 —— 守护的是契约，而非某个具体实现。
        EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.archived(1))
                .as("topK=1 时只返回 1 条")
                .hasSize(1);
        assertThat(store.archived(2))
                .as("topK=2 时只返回 2 条")
                .hasSize(2);
        assertThat(store.archived(5))
                .as("topK=5 时返回全部 5 条")
                .hasSize(5);
        assertThat(store.archived(10))
                .as("topK 大于实际条数时返回全部")
                .hasSize(5);
    }

    @Test
    @DisplayName("5.3 mem0 的归档查询按发生时间降序 —— 最近的归档在前")
    void mem0ArchiveIsSortedByRecency() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(
                archivedEntry("e-old", "2026-11-01T00:00:00Z"),
                archivedEntry("e-new", "2026-11-10T00:00:00Z"),
                archivedEntry("e-mid", "2026-11-05T00:00:00Z"));

        EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.archived(2))
                .extracting(Episode::id)
                .as("最近的归档在前，且受 topK 约束")
                .containsExactly("e-new", "e-mid");
    }

    @Test
    @DisplayName("5.3 mem0 的归档查询把条数上限下推到服务端 —— 少拉数据")
    void mem0ArchivePushesTopKDownToTheService() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(archivedEntry("e-1", "2026-11-10T00:00:00Z"));

        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);
        store.archived(3);

        assertThat(client.listCalls)
                .as("归档查询必须经带上限的列表接口 —— 否则拉全量再丢弃")
                .hasSize(1);
        assertThat(client.listCalls.get(0).topK())
                .as("条数上限必须下推到服务端")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("5.3 服务端忽略 limit 时，本地仍必须截断 —— 契约由调用方兜底")
    void mem0ArchiveTruncatesLocallyWhenServiceIgnoresLimit() {
        FakeMem0Client client = new FakeMem0Client();
        // 假客户端无视 topK，返回全量 —— 模拟服务端不认 limit。
        client.entries = List.of(
                archivedEntry("e-1", "2026-11-10T00:00:00Z"),
                archivedEntry("e-2", "2026-11-10T01:00:00Z"),
                archivedEntry("e-3", "2026-11-10T02:00:00Z"));

        EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.archived(2))
                .as("服务端不遵守 limit 时，本地截断仍然保证契约")
                .hasSize(2);
    }

    @Test
    @DisplayName("5.3 mem0 的归档查询拒绝非正的上限")
    void mem0ArchiveRejectsNonPositiveTopK() {
        FakeMem0Client client = new FakeMem0Client();
        EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThatThrownBy(() -> store.archived(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.archived(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.3 mem0 的归档查询仍然受作用域约束 —— 读不到别的主体的归档")
    void mem0ArchiveRemainsScopeConstrained() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(
                new Mem0Client.MemoryEntry("e-1", "tenant-1", "alice", "alice 的归档情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), true),
                new Mem0Client.MemoryEntry("e-2", "tenant-1", "bob", "bob 的归档情景", 1.0d,
                        Instant.parse("2026-11-10T01:00:00Z"), true),
                new Mem0Client.MemoryEntry("e-3", "tenant-2", "alice", "别的租户的归档情景", 1.0d,
                        Instant.parse("2026-11-10T02:00:00Z"), true));

        EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.archived(10))
                .as("归档不是跨主体读取的旁路")
                .extracting(Episode::id)
                .containsExactly("e-1");
    }

    /** 构造一条已归档的情景条目。 */
    private static Mem0Client.MemoryEntry archivedEntry(String id, String createdAt) {
        return new Mem0Client.MemoryEntry(
                id, "tenant-1", "alice", "归档情景 " + id, 1.0d, Instant.parse(createdAt), true);
    }

    /** 构造固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }
}
