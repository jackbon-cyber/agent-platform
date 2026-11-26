package io.github.itaudio.agentplatform.adapter.memory.mem0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0EpisodicStore.Mem0Client;
import io.github.itaudio.agentplatform.spi.memory.Episode;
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
 * mem0 情景记忆适配器的行为守护（5.3）。
 *
 * <p><b>测被测对象</b>：本测试断言的是 {@link Mem0EpisodicStore} 的行为 ——
 * 作用域如何进请求、响应如何转成情景、错误如何映射。
 */
class Mem0EpisodicStoreTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    /** 可切换当前作用域的解析器。 */
    private static final class MutableScopeResolver implements ScopeResolver {
        private MemoryScope scope;

        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }

    /** 记录收到的请求、并返回预置响应的假客户端。 */
    private static final class FakeMem0Client implements Mem0Client {

        private final List<AddRequest> addedRequests = new ArrayList<>();
        private final List<SearchCall> searchCalls = new ArrayList<>();
        private final List<ArchiveCall> archiveCalls = new ArrayList<>();
        private List<MemoryEntry> entries = List.of();
        private RuntimeException failure;

        @Override
        public void add(AddRequest request) {
            addedRequests.add(request);
        }

        @Override
        public List<MemoryEntry> search(String query, int topK, String tenantId, String ownerKey) {
            searchCalls.add(new SearchCall(query, topK, tenantId, ownerKey));
            if (failure != null) {
                throw failure;
            }
            return entries;
        }

        @Override
        public List<MemoryEntry> list(String tenantId, String ownerKey) {
            if (failure != null) {
                throw failure;
            }
            return entries;
        }

        @Override
        public List<MemoryEntry> list(String tenantId, String ownerKey, int topK) {
            if (failure != null) {
                throw failure;
            }
            return entries;
        }

        @Override
        public boolean archive(String id, String tenantId, String ownerKey) {
            archiveCalls.add(new ArchiveCall(id, tenantId, ownerKey));
            return true;
        }
    }

    /** 检索调用记录。 */
    private record SearchCall(String query, int topK, String tenantId, String ownerKey) {
    }

    /** 归档调用记录。 */
    private record ArchiveCall(String id, String tenantId, String ownerKey) {
    }

    @Test
    @DisplayName("5.3 写入时把当前作用域带进请求 —— 过滤发生在服务端")
    void appendSendsCurrentScopeToTheService() {
        FakeMem0Client client = new FakeMem0Client();
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        store.append("一次重要会议");

        assertThat(client.addedRequests).hasSize(1);
        assertThat(client.addedRequests.get(0).tenantId()).isEqualTo("tenant-1");
        assertThat(client.addedRequests.get(0).ownerKey()).isEqualTo("alice");
        assertThat(client.addedRequests.get(0).content()).isEqualTo("一次重要会议");
    }

    @Test
    @DisplayName("5.3 检索时把当前作用域带进请求 —— 调用方无需传过滤条件")
    void recallSendsCurrentScopeToTheService() {
        FakeMem0Client client = new FakeMem0Client();
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, resolver, FIXED_CLOCK);

        store.recall("会议", 5);
        resolver.switchTo("tenant-2", "bob");
        store.recall("会议", 5);

        assertThat(client.searchCalls).hasSize(2);
        assertThat(client.searchCalls.get(0).tenantId()).isEqualTo("tenant-1");
        assertThat(client.searchCalls.get(0).ownerKey()).isEqualTo("alice");
        assertThat(client.searchCalls.get(1).tenantId()).isEqualTo("tenant-2");
        assertThat(client.searchCalls.get(1).ownerKey()).isEqualTo("bob");
    }

    @Test
    @DisplayName("5.3 响应中属于别的主体的条目被本地丢弃 —— 纵深防御")
    void entriesFromAnotherScopeAreDroppedLocally() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(
                new Mem0Client.MemoryEntry(
                        "e-1", "tenant-1", "alice", "alice 的情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), false),
                new Mem0Client.MemoryEntry(
                        "e-2", "tenant-1", "bob", "bob 的情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), false),
                new Mem0Client.MemoryEntry(
                        "e-3", "tenant-2", "alice", "别的租户的情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), false));
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        List<Episode> episodes = store.recall("情景", 10);

        assertThat(episodes)
                .as("服务端过滤失效时，本地仍不得接纳别的主体的情景")
                .hasSize(1);
        assertThat(episodes.get(0).ownerKey()).isEqualTo("alice");
    }

    @Test
    @DisplayName("5.3 已归档的情景不在活跃列表中")
    void archivedEntriesAreExcludedFromActiveList() {
        FakeMem0Client client = new FakeMem0Client();
        client.entries = List.of(
                new Mem0Client.MemoryEntry(
                        "e-1", "tenant-1", "alice", "活跃情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), false),
                new Mem0Client.MemoryEntry(
                        "e-2", "tenant-1", "alice", "已归档情景", 1.0d,
                        Instant.parse("2026-11-10T00:00:00Z"), true));
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.all())
                .as("归档情景退出活跃列表，但记录仍在服务端")
                .hasSize(1);
        assertThat(store.all().get(0).content()).isEqualTo("活跃情景");
    }

    @Test
    @DisplayName("5.3 归档调用带当前作用域")
    void archiveSendsCurrentScopeToTheService() {
        FakeMem0Client client = new FakeMem0Client();
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThat(store.archive("e-1")).isTrue();

        assertThat(client.archiveCalls).hasSize(1);
        assertThat(client.archiveCalls.get(0).tenantId()).isEqualTo("tenant-1");
        assertThat(client.archiveCalls.get(0).ownerKey()).isEqualTo("alice");
    }

    @Test
    @DisplayName("5.3 mem0 客户端异常原样透出 —— 不吞掉远端失败")
    void clientFailurePropagates() {
        FakeMem0Client client = new FakeMem0Client();
        client.failure = new Mem0EpisodicStore.Mem0ClientException("mem0 服务端故障（HTTP 500）", null);
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThatThrownBy(() -> store.recall("情景", 5))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("500");
    }

    @Test
    @DisplayName("5.3 参数非法时立即拒绝")
    void rejectsInvalidArguments() {
        FakeMem0Client client = new FakeMem0Client();
        Mem0EpisodicStore store = new Mem0EpisodicStore(client, scopeOf("alice"), FIXED_CLOCK);

        assertThatThrownBy(() -> store.append(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recall("", 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recall("情景", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.archive(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.3 请求体的元数据带作用域 —— HTTP 层的过滤依据")
    void addRequestPayloadCarriesScopeMetadata() {
        Mem0Client.AddRequest request =
                new Mem0Client.AddRequest("e-1", "内容", "tenant-1", "alice", 0.8d, Instant.EPOCH);

        assertThat(request.toPayload())
                .as("mem0 的过滤依据必须进请求体")
                .containsKey("metadata");
        assertThat(request.toPayload().get("metadata").toString())
                .contains("tenant-1")
                .contains("alice");
    }

    /** 构造固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }
}
