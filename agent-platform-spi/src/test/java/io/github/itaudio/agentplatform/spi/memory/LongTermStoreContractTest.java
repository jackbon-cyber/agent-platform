package io.github.itaudio.agentplatform.spi.memory;

import static io.github.itaudio.agentplatform.spi.memory.MemoryContractSignatures.assertNoScopeParameters;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 长期记忆契约的语义守护（R-T5-1、R-T5-2）。
 *
 * <p><b>核心断言</b>：调用方<b>无法</b>传入过滤条件，
 * 而存储层仍然只返回当前归属主体的记录 —— 5.1 的验收句
 * 「验证未传过滤条件时仍只返回当前归属主体的记录」。
 */
class LongTermStoreContractTest {

    /** 固定时钟 —— 让创建时间可断言。 */
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    /** 可切换当前作用域的解析器 —— 模拟「当前请求上下文」。 */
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

    /**
     * 契约签名上不得存在「按作用域过滤」的方法。
     *
     * <p>判据有二：
     * <ul>
     *   <li>不得出现 {@link MemoryScope} 类型的参数；</li>
     *   <li>不得出现名为 {@code tenantId} / {@code ownerKey} / {@code scope}
     *       的参数 —— 那正是「把过滤责任交给调用方」的口子。</li>
     * </ul>
     *
     * <p>注意不能简单地禁止一切 {@link String} 参数：
     * {@code find(String id)} 与 {@code append(String content)} 里的字符串
     * 是标识与内容，不是作用域。
     */
    @Test
    @DisplayName("5.1 检索不得接收任何作用域过滤参数 —— 签名上就没有这条路")
    void storeContractMustNotExposeScopeFilterParameters() {
        assertNoScopeParameters(LongTermStore.class);
    }
    @Test
    @DisplayName("5.1 未传任何过滤条件时，检索只返回当前归属主体的记录")
    void searchWithoutAnyFilterReturnsOnlyCurrentOwnerRecords() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        store.remember("alice 的项目 Alpha 进展");
        store.remember("alice 喜欢用 PostgreSQL");
        resolver.switchTo("tenant-a", "bob");
        store.remember("bob 的项目 Beta 进展");
        store.remember("bob 喜欢用 MySQL");

        // 调用方没有传任何过滤条件 —— 只有检索词与 topK。
        List<MemoryRecord> hits = store.search("进展", 10);

        assertThat(hits)
                .as("只应返回 bob（当前作用域）的记录")
                .hasSize(1);
        assertThat(hits.get(0).ownerKey()).isEqualTo("bob");
        assertThat(hits.get(0).content()).isEqualTo("bob 的项目 Beta 进展");
    }

    @Test
    @DisplayName("5.1 跨租户也不可见 —— 作用域的两个维度都要过滤")
    void crossTenantRecordsAreInvisible() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        store.remember("共享关键词的记忆");
        resolver.switchTo("tenant-b", "alice");

        assertThat(store.search("共享", 10))
                .as("同 ownerKey 不同 tenantId 也必须隔离")
                .isEmpty();
    }

    @Test
    @DisplayName("5.1 忘记与按标识读取同样受作用域约束")
    void findAndForgetAreScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord aliceRecord = store.remember("alice 的私密记录");
        resolver.switchTo("tenant-a", "bob");

        assertThat(store.find(aliceRecord.id()))
                .as("读不到别的主体的记录")
                .isEmpty();
        assertThat(store.forget(aliceRecord.id()))
                .as("不得删除别的主体的记录")
                .isFalse();

        resolver.switchTo("tenant-a", "alice");
        assertThat(store.find(aliceRecord.id())).isPresent();
    }

    @Test
    @DisplayName("5.1 归并只作用于当前作用域的记录")
    void consolidateIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord aliceRecord = store.remember("alice 的记录");
        resolver.switchTo("tenant-a", "bob");
        MemoryRecord bobRecord = store.remember("bob 的记录");

        MemoryRecord consolidated = store.consolidate(List.of(aliceRecord.id(), bobRecord.id())).orElseThrow();

        assertThat(consolidated.content())
                .as("别的主体的记录不得被并入归并结果")
                .contains("bob 的记录")
                .doesNotContain("alice 的记录");
        assertThat(store.find(bobRecord.id()))
                .as("bob 的记录已退出活跃召回集")
                .isEmpty();

        resolver.switchTo("tenant-a", "alice");
        assertThat(store.find(aliceRecord.id()))
                .as("alice 的记录没有被 bob 的归并操作动过")
                .isPresent();
    }

    @Test
    @DisplayName("5.1 归并后保留全部原始内容 —— 信息不丢")
    void consolidatePreservesAllOriginalContent() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord first = store.remember("第一段：会议纪要");
        MemoryRecord second = store.remember("第二段：待办事项");
        MemoryRecord third = store.remember("第三段：风险提示");

        MemoryRecord consolidated = store.consolidate(List.of(first.id(), second.id(), third.id())).orElseThrow();

        assertThat(consolidated.content())
                .as("归并后的内容必须包含全部原始内容")
                .contains("第一段：会议纪要")
                .contains("第二段：待办事项")
                .contains("第三段：风险提示");
        assertThat(store.find(first.id()))
                .as("原始记录已退出活跃召回集")
                .isEmpty();
        assertThat(store.find(second.id())).isEmpty();
        assertThat(store.find(third.id())).isEmpty();
        assertThat(store.find(consolidated.id())).isPresent();
        assertThat(store.search("风险提示", 10))
                .as("归并后的记录仍可被检索到，且仍带全部原始内容")
                .hasSize(1);
    }

    @Test
    @DisplayName("5.1 遗忘是软删除 —— 记录退出检索但归档可追溯")
    void forgetIsSoftDeleteAndRemainsTraceable() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        InMemoryLongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord record = store.remember("待遗忘的记忆");

        assertThat(store.forget(record.id())).isTrue();

        assertThat(store.find(record.id()))
                .as("遗忘后不再出现在读取结果中")
                .isEmpty();
        assertThat(store.search("待遗忘", 10))
                .as("遗忘后不再出现在检索结果中")
                .isEmpty();
        assertThat(store.archivedRecords())
                .as("记录仍在归档区 —— 内容可追溯")
                .hasSize(1);
        assertThat(store.archivedRecords().get(0).content()).isEqualTo("待遗忘的记忆");
    }

    @Test
    @DisplayName("5.1 归并后原始记录进入归档区 —— 与 PgVector 软删除语义一致")
    void consolidateArchivesOriginalRecords() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        InMemoryLongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord first = store.remember("第一段：需求评审");
        MemoryRecord second = store.remember("第二段：技术方案");

        store.consolidate(List.of(first.id(), second.id()));

        assertThat(store.archivedRecords())
                .as("被归并的原始记录归档而非物理删除")
                .hasSize(2);
        assertThat(store.archivedRecords())
                .extracting(MemoryRecord::content)
                .containsExactlyInAnyOrder("第一段：需求评审", "第二段：技术方案");
    }

    @Test
    @DisplayName("5.1 归档区也受作用域约束 —— 读不到别的主体的归档")
    void archiveIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        InMemoryLongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord aliceRecord = store.remember("alice 的记录");
        store.forget(aliceRecord.id());
        resolver.switchTo("tenant-a", "bob");

        assertThat(store.archivedRecords())
                .as("不得看到别的主体的归档记录")
                .isEmpty();
    }

    @Test
    @DisplayName("5.1 作用域参数非法时立即拒绝，而不是放行空作用域")
    void memoryScopeRejectsBlankIdentifiers() {
        assertThatThrownBy(() -> new MemoryScope(" ", "alice"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MemoryScope("tenant-a", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.1 写入的记录带上当前作用域的归属信息")
    void writtenRecordCarriesScopeInformation() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord record = store.remember("一条记忆");

        assertThat(record.tenantId()).isEqualTo("tenant-a");
        assertThat(record.ownerKey()).isEqualTo("alice");
        assertThat(record.scope()).isEqualTo(new MemoryScope("tenant-a", "alice"));
    }

    @Test
    @DisplayName("5.1 topK 为非正数时拒绝 —— 不能靠非法参数绕过限制")
    void searchRejectsNonPositiveTopK() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        assertThatThrownBy(() -> store.search("记忆", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.search("  ", 5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
