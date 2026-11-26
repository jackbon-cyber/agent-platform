package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Chroma 检索适配器的协议往返测试 —— 用<b>真实 HTTP 服务端</b>验证协议形态。
 *
 * <p><b>为什么起真实服务端而不是 mock HTTP 客户端</b>：
 * mock 掉 HTTP 客户端等于把「协议是否说得通」这一段验证删掉了 ——
 * 而协议恰恰是本适配器最可能出错的地方：
 * 请求路径、请求方法、请求体字段名、响应结构，
 * 任何一处与 Chroma 真实 API 对不上，mock 都测不出来。
 *
 * <p><b>本机无 Chroma 服务时的处理口径</b>：
 * 本测试<b>不</b>依赖真实 Chroma 服务 ——
 * 它验证的是「适配器按 Chroma v2 API 的形态构造请求并解析响应」，
 * 而 Chroma 服务端的检索质量由 Chroma 自己负责。
 * 这一点与本仓库既有的 mem0 适配器验证口径一致（协议级假服务端）。
 *
 * <p><b>假服务端带真实语义</b>：
 * 服务端真的<b>按集合隔离数据</b> ——
 * 不同知识库映射到不同集合，查询只在该集合内检索。
 * 否则测到的就不是「隔离是否生效」，而是另一条（更弱的）实现路径。
 */
class ChromaRetrieverAdapterTest {

    /** 契约断言使用的向量维度。 */
    private static final int VECTOR_DIMENSION = 64;

    /** 协议级桩服务端。 */
    private ChromaFakeServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new ChromaFakeServer();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    /**
     * 创建一个指向桩服务端的 Chroma 检索适配器。
     *
     * @return 适配器
     */
    private ChromaRetrieverAdapter newAdapter() {
        return ChromaFakeServer.adapterFor(server.baseUri(), VECTOR_DIMENSION);
    }

    @Test
    @DisplayName("Chroma 写入的文档可被检索回")
    void indexedDocumentIsRetrievable() {
        ChromaRetrieverAdapter adapter = newAdapter();
        adapter.index("kb", List.of(
                new KnowledgeDocument("src-1", "契约测试命中片段", Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(
                RetrievalQuery.of("kb", "契约测试命中片段", 10, RetrievalMode.VECTOR));

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).sourceId()).isEqualTo("src-1");
        assertThat(hits.get(0).snippet()).isEqualTo("契约测试命中片段");
    }

    @Test
    @DisplayName("Chroma 知识库隔离由集合边界保证 —— 别的知识库读不到")
    void knowledgeBaseIsolationIsEnforcedByCollectionBoundary() {
        ChromaRetrieverAdapter adapter = newAdapter();
        adapter.index("kb", List.of(
                new KnowledgeDocument("src-1", "契约测试命中片段", Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(
                RetrievalQuery.of("other-kb", "契约测试命中片段", 10, RetrievalMode.VECTOR));

        assertThat(hits)
                .as("别的知识库的片段不得出现在本知识库的检索结果里 —— 知识库隔离是硬要求")
                .isEmpty();
    }

    @Test
    @DisplayName("Chroma 命中按相关度降序返回 —— 最相关的在最前")
    void hitsAreOrderedByDescendingRelevance() {
        ChromaRetrieverAdapter adapter = newAdapter();
        adapter.index("kb", List.of(
                new KnowledgeDocument("far", "完全无关的另一段文本内容", Map.of()),
                new KnowledgeDocument("near", "契约测试命中片段", Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(
                RetrievalQuery.of("kb", "契约测试命中片段", 10, RetrievalMode.VECTOR));

        assertThat(hits).hasSizeGreaterThanOrEqualTo(2);
        assertThat(hits.get(0).score())
                .as("最相关的命中必须排在最前 —— 否则答案会以最不相关的片段开头")
                .isGreaterThanOrEqualTo(hits.get(1).score());
    }

    @Test
    @DisplayName("Chroma 返回条数不超过上限 —— 上限必须下推到服务端")
    void topKLimitIsPushedDownToTheServer() {
        ChromaRetrieverAdapter adapter = newAdapter();
        adapter.index("kb", List.of(
                new KnowledgeDocument("a", "第一段内容", Map.of()),
                new KnowledgeDocument("b", "第二段内容", Map.of()),
                new KnowledgeDocument("c", "第三段内容", Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(
                RetrievalQuery.of("kb", "内容", 2, RetrievalMode.VECTOR));

        assertThat(hits).hasSizeLessThanOrEqualTo(2);
    }

    @Test
    @DisplayName("Chroma 删除来源标识后不再被检索到")
    void deletedSourceIsNotRetrievable() {
        ChromaRetrieverAdapter adapter = newAdapter();
        adapter.index("kb", List.of(
                new KnowledgeDocument("src-1", "契约测试命中片段", Map.of())));
        adapter.delete("kb", List.of("src-1"));

        List<RetrievalHit> hits = adapter.retrieve(
                RetrievalQuery.of("kb", "契约测试命中片段", 10, RetrievalMode.VECTOR));

        assertThat(hits).isEmpty();
    }

    @Test
    @DisplayName("Chroma 如实声明向量维度 —— 装配期据此比对定义要求")
    void vectorDimensionIsDeclaredTruthfully() {
        ChromaRetrieverAdapter adapter = newAdapter();

        assertThat(adapter.capability().attribute(PortCapability.VECTOR_DIMENSION))
                .as("向量维度必须被如实声明 —— 谎报会让装配期校验通过却与运行期行为相反")
                .contains(String.valueOf(VECTOR_DIMENSION));
    }

    @Test
    @DisplayName("Chroma 声明为非降级实现")
    void degradationStateIsDeclared() {
        ChromaRetrieverAdapter adapter = newAdapter();

        assertThat(adapter.capability().attribute(KnowledgeRetrieverPort.DEGRADED))
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .contains("false");
    }

    @Test
    @DisplayName("Chroma 空查询被拒绝")
    void nullQueryIsRejected() {
        ChromaRetrieverAdapter adapter = newAdapter();

        assertThatThrownBy(() -> adapter.retrieve(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Chroma 服务端故障时翻译成端口异常 —— 端口零技术栈承诺不被破坏")
    void serverFailureIsTranslatedIntoPortException() {
        ChromaRetrieverAdapter adapter = new ChromaRetrieverAdapter(
                new ChromaHttpClient(URI.create("http://127.0.0.1:1"), "contract-key"),
                new LexicalBagEmbeddingStrategy(VECTOR_DIMENSION));

        assertThatThrownBy(() -> adapter.retrieve(
                RetrievalQuery.of("kb", "契约测试命中片段", 10, RetrievalMode.VECTOR)))
                .isInstanceOf(KnowledgeRetrieverPort.KnowledgeRetrieverException.class)
                .hasMessageContaining("检索失败");
    }
}
