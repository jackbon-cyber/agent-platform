package io.github.itaudio.agentplatform.adapter.knowledge.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * HTTP 检索后端的契约行为守护。
 *
 * <p><b>为什么用假客户端而不是真起服务</b>（环境约束）：
 * 本机无法访问真实检索服务；且客户端是<b>窄接口</b>，
 * 注入假实现即可验证「后端如何编排契约」——
 * 条数上限是否下推、错误是否映射为可定位的契约异常。
 */
class HttpKnowledgeProviderTest {

    /** 构造一篇文档。 */
    private static KnowledgeDocument document(String sourceId, String content) {
        return new KnowledgeDocument(sourceId, content, Map.of("author", "alice"));
    }

    @Test
    @DisplayName("入库把来源标识与元数据一并传给检索服务")
    void ingestPassesSourceIdAndMetadata() {
        FakeClient client = new FakeClient();
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        KnowledgeDocument stored = provider.ingest("kb-1", document("src-1", "内容"));

        assertThat(client.lastKnowledgeId()).isEqualTo("kb-1");
        assertThat(client.lastIndexed().get("source_id")).isEqualTo("src-1");
        assertThat(client.lastIndexed().get("content")).isEqualTo("内容");
        assertThat(stored.sourceId()).isEqualTo("src-1");
        assertThat(stored.knowledgeId())
                .as("入库后文档必须携带其归属的知识库标识")
                .isEqualTo("kb-1");
    }

    @Test
    @DisplayName("条数上限下推到检索服务")
    void topKIsPushedDownToTheService() {
        FakeClient client = new FakeClient();
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        provider.retrieve("kb-1", "查询", 3);

        assertThat(client.lastTopK()).isEqualTo(3);
    }

    @Test
    @DisplayName("服务端违约返回超量时，实现侧仍按上限截断")
    void retrievedCountIsTruncatedEvenIfTheServiceIgnoresTopK() {
        FakeClient client = new FakeClient();
        // 假客户端无视 limit，返回 5 条。
        client.documents.addAll(List.of(
                Map.of("source_id", "s1", "content", "c1"),
                Map.of("source_id", "s2", "content", "c2"),
                Map.of("source_id", "s3", "content", "c3"),
                Map.of("source_id", "s4", "content", "c4"),
                Map.of("source_id", "s5", "content", "c5")));
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        List<KnowledgeDocument> hits = provider.retrieve("kb-1", "查询", 2);

        assertThat(hits)
                .as("返回条数不得超过上限 —— 上限在实现侧生效")
                .hasSize(2);
    }

    @Test
    @DisplayName("检索结果的每条文档都携带归属知识库标识")
    void retrievedDocumentsCarryTheKnowledgeBaseId() {
        FakeClient client = new FakeClient();
        client.documents.add(Map.of("source_id", "s1", "content", "c1"));
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        List<KnowledgeDocument> hits = provider.retrieve("kb-1", "查询", 10);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).knowledgeId()).isEqualTo("kb-1");
    }

    @Test
    @DisplayName("入库失败返回可定位的契约异常")
    void ingestFailureIsMappedToALocatableContractException() {
        FakeClient client = new FakeClient();
        client.failure = new KnowledgeServiceClient.RetrievalClientException("服务返回 503");
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        assertThatThrownBy(() -> provider.ingest("kb-1", document("src-1", "内容")))
                .isInstanceOf(KnowledgeProvider.KnowledgeProviderException.class)
                .hasMessageContaining("kb-1")
                .hasMessageContaining("src-1")
                .hasMessageContaining("503");
    }

    @Test
    @DisplayName("检索失败返回可定位的契约异常")
    void retrievalFailureIsMappedToALocatableContractException() {
        FakeClient client = new FakeClient();
        client.failure = new KnowledgeServiceClient.RetrievalClientException("服务不可达");
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        assertThatThrownBy(() -> provider.retrieve("kb-1", "查询", 5))
                .isInstanceOf(KnowledgeProvider.KnowledgeProviderException.class)
                .hasMessageContaining("kb-1")
                .hasMessageContaining("服务不可达");
    }

    @Test
    @DisplayName("可用性由探测器决定")
    void availabilityIsDelegatedToTheProbe() {
        FakeClient client = new FakeClient();

        assertThat(new HttpKnowledgeProvider(client, () -> true).available()).isTrue();
        assertThat(new HttpKnowledgeProvider(client, () -> false).available()).isFalse();
    }

    @Test
    @DisplayName("非法参数被拒绝")
    void invalidArgumentsAreRejected() {
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(new FakeClient(), () -> true);

        assertThatThrownBy(() -> provider.retrieve("kb", "查询", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.retrieve(" ", "查询", 5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.retrieve("kb", "  ", 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 记录调用参数的假客户端。 */
    private static final class FakeClient implements KnowledgeServiceClient {

        /** 最近一次入库的知识库标识。 */
        private String lastKnowledgeId;

        /** 最近一次入库的文档字段。 */
        private final Map<String, Object> lastIndexed = new LinkedHashMap<>();

        /** 最近一次检索的条数上限。 */
        private int lastTopK;

        /** 服务端返回的文档。 */
        private final List<Map<String, Object>> documents = new ArrayList<>();

        /** 预设的失败。 */
        private RuntimeException failure;

        @Override
        public void index(String knowledgeId, Map<String, Object> document) {
            if (failure != null) {
                throw failure;
            }
            this.lastKnowledgeId = knowledgeId;
            this.lastIndexed.clear();
            this.lastIndexed.putAll(document);
        }

        @Override
        public List<Map<String, Object>> search(String knowledgeId, String query, int topK) {
            if (failure != null) {
                throw failure;
            }
            this.lastTopK = topK;
            return List.copyOf(documents);
        }

        @Override
        public List<String> listSourceIds(String knowledgeId) {
            if (failure != null) {
                throw failure;
            }
            List<String> sourceIds = new ArrayList<>();
            for (Map<String, Object> document : documents) {
                Object sourceId = document.get("source_id");
                if (sourceId != null) {
                    sourceIds.add(String.valueOf(sourceId));
                }
            }
            return sourceIds;
        }

        String lastKnowledgeId() {
            return lastKnowledgeId;
        }

        Map<String, Object> lastIndexed() {
            return lastIndexed;
        }

        int lastTopK() {
            return lastTopK;
        }
    }

    /** 断言辅助 —— 保持 Set 的导入被使用。 */
    @Test
    void sourceIdsAreListedForTheKnowledgeBase() {
        FakeClient client = new FakeClient();
        client.documents.add(Map.of("source_id", "s1", "content", "c1"));
        HttpKnowledgeProvider provider = new HttpKnowledgeProvider(client, () -> true);

        Set<String> sourceIds = provider.ingestedSourceIds("kb-1");

        assertThat(sourceIds).containsExactly("s1");
    }
}
