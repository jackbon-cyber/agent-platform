package io.github.itaudio.agentplatform.spi.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 知识检索契约的语义守护（5.5、5.6）。
 *
 * <p><b>覆盖的验收句</b>：
 * <ul>
 *   <li>5.5「验证返回文档均属该知识库、条数上限生效、来源标识可回溯」；</li>
 *   <li>5.6「验证入库后可被检索命中且重复入库不产生静默重复」。</li>
 * </ul>
 *
 * <p><b>为什么契约语义放在 SPI 测</b>：SPI 的内存实现是契约语义的承载者，
 * 它必须<b>始终</b>执行 —— 不能因为外部服务不可用就被跳过。
 */
class KnowledgeProviderContractTest {

    /** 构造一篇文档。 */
    private static KnowledgeDocument document(String sourceId, String content) {
        return new KnowledgeDocument(sourceId, content, Map.of("author", "alice"));
    }

    @Test
    @DisplayName("5.5 检索只返回该知识库的文档 —— 别的知识库不可见")
    void retrieveReturnsOnlyDocumentsOfTheRequestedKnowledgeBase() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();
        provider.ingest("kb-alpha", document("src-1", "Alpha 知识库的文档"));
        provider.ingest("kb-beta", document("src-2", "Beta 知识库的文档"));

        List<KnowledgeDocument> hits = provider.retrieve("kb-alpha", "知识库", 10);

        assertThat(hits)
                .as("只能返回请求的知识库中的文档")
                .hasSize(1);
        assertThat(hits.get(0).sourceId()).isEqualTo("src-1");
        assertThat(hits.get(0).knowledgeId())
                .as("文档必须携带其归属的知识库标识")
                .isEqualTo("kb-alpha");
    }

    @Test
    @DisplayName("5.5 条数上限生效 —— 命中数多于上限时按上限截断")
    void retrieveRespectsTheTopKLimit() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();
        for (int index = 1; index <= 5; index++) {
            provider.ingest("kb", document("src-" + index, "第 " + index + " 篇文档"));
        }

        List<KnowledgeDocument> hits = provider.retrieve("kb", "文档", 2);

        assertThat(hits)
                .as("返回条数不得超过上限")
                .hasSize(2);
    }

    @Test
    @DisplayName("5.5 来源标识可回溯 —— 检索结果中每条都带来源标识")
    void retrievedDocumentsCarryTraceableSourceIds() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();
        provider.ingest("kb", document("src-traceable", "可回溯的文档"));

        List<KnowledgeDocument> hits = provider.retrieve("kb", "可回溯", 10);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sourceId()).isEqualTo("src-traceable");
        assertThat(hits.get(0).metadata())
                .as("元数据随文档一同流转")
                .containsEntry("author", "alice");
    }

    @Test
    @DisplayName("5.5 同一知识库下多次检索返回可区分的来源标识")
    void multipleRetrievalsReturnDistinguishableSourceIds() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();
        provider.ingest("kb", document("src-a", "文档 A 的内容"));
        provider.ingest("kb", document("src-b", "文档 B 的内容"));

        List<String> firstRun = provider.retrieve("kb", "文档", 10).stream()
                .map(KnowledgeDocument::sourceId).toList();
        List<String> secondRun = provider.retrieve("kb", "文档", 10).stream()
                .map(KnowledgeDocument::sourceId).toList();

        assertThat(firstRun).containsExactlyInAnyOrder("src-a", "src-b");
        assertThat(secondRun)
                .as("多次检索必须返回可区分的来源标识 —— 来源信息不丢失")
                .containsExactlyInAnyOrder("src-a", "src-b");
    }

    @Test
    @DisplayName("5.6 入库后可被检索命中")
    void ingestedDocumentIsRetrievable() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();

        KnowledgeDocument ingested = provider.ingest("kb", document("src-hit", "入库后可被命中的内容"));

        List<KnowledgeDocument> hits = provider.retrieve("kb", "命中", 10);
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sourceId()).isEqualTo(ingested.sourceId());
        assertThat(hits.get(0).sourceId())
                .as("来源标识在检索结果中可见")
                .isEqualTo("src-hit");
    }

    @Test
    @DisplayName("5.6 重复入库产生可识别的更新 —— 该来源仍只对应一份有效文档")
    void repeatedIngestUpdatesRatherThanDuplicating() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();

        provider.ingest("kb", document("src-dup", "第一版内容"));
        provider.ingest("kb", document("src-dup", "第二版内容"));

        assertThat(provider.ingestedSourceIds("kb"))
                .as("同一来源标识在库中只对应一份生效文档")
                .containsExactly("src-dup");
        List<KnowledgeDocument> hits = provider.retrieve("kb", "内容", 10);
        assertThat(hits)
                .as("重复入库不得产生静默重复")
                .hasSize(1);
        assertThat(hits.get(0).content())
                .as("重复入库表现为更新 —— 内容取最新一版")
                .isEqualTo("第二版内容");
    }

    @Test
    @DisplayName("5.6 入库失败返回可定位的错误")
    void ingestFailureReturnsALocatableError() {
        KnowledgeProvider provider = new FailingProvider();

        assertThatThrownBy(() -> provider.ingest("kb", document("src", "内容")))
                .isInstanceOf(KnowledgeProvider.KnowledgeProviderException.class)
                .hasMessageContaining("kb")
                .hasMessageContaining("src");
    }

    @Test
    @DisplayName("5.5 非法参数被拒绝 —— 不能靠非法参数绕过上限")
    void retrieveRejectsInvalidArguments() {
        InMemoryKnowledgeProvider provider = new InMemoryKnowledgeProvider();

        assertThatThrownBy(() -> provider.retrieve("kb", "查询", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.retrieve(" ", "查询", 5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.retrieve("kb", "  ", 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("契约对象拒绝非法字段")
    void knowledgeDocumentRejectsInvalidFields() {
        assertThatThrownBy(() -> new KnowledgeDocument(" ", "内容", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeDocument("src", null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeDocument("src", "内容", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 总是失败的后端 —— 用于验证入库失败的可定位错误。 */
    private static final class FailingProvider implements KnowledgeProvider {

        @Override
        public String id() {
            return "failing";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
            throw new KnowledgeProvider.KnowledgeProviderException(
                    "知识库 " + knowledgeId + " 写入来源 " + document.sourceId() + " 失败: 磁盘已满");
        }

        @Override
        public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
            throw new KnowledgeProvider.KnowledgeProviderException(
                    "知识库 " + knowledgeId + " 检索失败: 服务不可达");
        }

        @Override
        public java.util.Set<String> ingestedSourceIds(String knowledgeId) {
            return java.util.Set.of();
        }
    }
}
