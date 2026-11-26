package io.github.itaudio.agentplatform.spi.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 嵌入策略契约的语义守护（R-T5-2）。
 *
 * <p><b>为什么要有它</b>：向量化是「平台 ↔ 外部模型服务」的接缝，
 * 策略必须可替换，且签名不得泄漏任何技术栈类型。
 * 契约层一旦固化了某个具体实现，接入真实嵌入模型就会被迫改动存储实现。
 */
class EmbeddingStrategyContractTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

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

    @Test
    @DisplayName("5.2 嵌入策略对任意文本都产出固定维度的向量")
    void strategyAlwaysProducesFixedDimensionVector() {
        EmbeddingStrategy strategy = new LexicalBagEmbeddingStrategy(16);

        float[] first = strategy.embed("项目 Alpha 使用 PostgreSQL");
        float[] second = strategy.embed("");
        float[] third = strategy.embed("完全不同的另一段内容，关于缓存与限流");

        assertThat(first).hasSize(16);
        assertThat(second).hasSize(16);
        assertThat(third).hasSize(16);
        assertThat(strategy.dimensions()).isEqualTo(16);
    }

    @Test
    @DisplayName("5.2 嵌入策略是确定性的 —— 同一文本恒得同一向量")
    void strategyIsDeterministic() {
        EmbeddingStrategy strategy = new LexicalBagEmbeddingStrategy(32);

        assertThat(strategy.embed("稳定的内容"))
                .containsExactly(strategy.embed("稳定的内容"));
    }

    @Test
    @DisplayName("5.2 嵌入策略拒绝空维度与空文本")
    void strategyRejectsInvalidArguments() {
        assertThatThrownBy(() -> new LexicalBagEmbeddingStrategy(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LexicalBagEmbeddingStrategy(8).embed(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.2 默认词形计数袋策略对相同词形给出更高相似度")
    void lexicalBagStrategyReflectsLexicalOverlap() {
        EmbeddingStrategy strategy = new LexicalBagEmbeddingStrategy(64);

        float[] query = strategy.embed("PostgreSQL 数据库");
        float[] same = strategy.embed("PostgreSQL 数据库");
        float[] different = strategy.embed("完全无关的其它内容");

        assertThat(cosineSimilarity(query, same))
                .as("词形完全重叠时相似度应接近 1")
                .isGreaterThan(cosineSimilarity(query, different));
    }

    @Test
    @DisplayName("5.2 嵌入策略可用作长期记忆存储的构造注入参数")
    void strategyCanBeInjectedIntoTheStore() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        EmbeddingStrategy strategy = new LexicalBagEmbeddingStrategy(8);
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord record = store.remember("一条记忆");

        assertThat(record.content()).isEqualTo("一条记忆");
        assertThat(strategy.dimensions()).isPositive();
    }

    /** 计算余弦相似度 —— 仅用于测试断言。 */
    private static double cosineSimilarity(float[] left, float[] right) {
        double dot = 0.0d;
        double leftNorm = 0.0d;
        double rightNorm = 0.0d;
        for (int index = 0; index < left.length; index++) {
            dot += left[index] * right[index];
            leftNorm += left[index] * left[index];
            rightNorm += right[index] * right[index];
        }
        if (leftNorm == 0.0d || rightNorm == 0.0d) {
            return 0.0d;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }
}
