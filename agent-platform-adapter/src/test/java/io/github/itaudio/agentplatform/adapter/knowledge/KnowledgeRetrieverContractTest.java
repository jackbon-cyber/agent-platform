package io.github.itaudio.agentplatform.adapter.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.KnowledgeRetrieverContract;
import io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaFakeServer;
import io.github.itaudio.agentplatform.adapter.knowledge.chroma.ChromaRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.http.HttpRetrievalAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.http.KnowledgeServiceClient;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryRetrieverAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalRetrieverAdapter;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 知识检索端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link KnowledgeRetrieverContract} 的全部断言约束。
 *
 * <p><b>为什么每个实现各有一个 Fixture</b>：
 * 检索端口是只读的，「造已知数据」的方式随实现而变 ——
 * 本地词法实现靠登记片段，HTTP 实现靠一个返回固定文档的假客户端。
 * 断言本身（{@link KnowledgeRetrieverContract}）只有一份，
 * 数据准备各一份 —— 这正是「断言不复制、数据准备按实现」的分界。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KnowledgeRetrieverContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么要登记</b>：门禁按「已验证实现清单」核对本次装配选中的实现。
     * 不登记的实现会被门禁拒绝进入装配 —— 这正是「新增实现却忘了加进契约测试」
     * 应当被拦住的情形。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemoryRetrieverAdapter.IMPLEMENTATION_ID,
                LocalLexicalRetrieverAdapter.IMPLEMENTATION_ID,
                HttpRetrievalAdapter.IMPLEMENTATION_ID,
                ChromaRetrieverAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("knowledge.retriever", implementationId);
        }
    }

    /**
     * Chroma 协议级桩服务端 —— 契约断言需要一个「说得通」的 Chroma 协议端。
     *
     * <p><b>为什么用桩服务端而不是真实 Chroma</b>：
     * 契约断言的对象是「适配器把服务响应翻译成检索命中」这段逻辑，
     * 服务端的检索质量由 Chroma 自己负责。
     * 但<b>协议形态</b>（路径、方法、字段名、响应结构）恰恰是最容易错的地方 ——
     * 所以这里起一个<b>真实 HTTP 服务端</b>复刻 Chroma v2 报文，
     * 而不是把 HTTP 客户端 mock 掉（mock 掉就等于把协议验证删了）。
     */
    private ChromaFakeServer chromaServer;

    /**
     * 启动 Chroma 桩服务端。
     *
     * @throws IOException 端口绑定失败时抛出
     */
    @org.junit.jupiter.api.BeforeAll
    void startChromaServer() throws IOException {
        chromaServer = new ChromaFakeServer();
    }

    /**
     * 停止 Chroma 桩服务端。
     */
    @org.junit.jupiter.api.AfterAll
    void stopChromaServer() {
        if (chromaServer != null) {
            chromaServer.close();
        }
    }

    /** 契约断言使用的向量维度 —— 仅用于验证生产实现如实声明维度。 */
    private static final int VECTOR_DIMENSION = 1536;

    @ParameterizedTest(name = "知识检索契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部知识检索实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, KnowledgeRetrieverContract.Fixture fixture) {
        KnowledgeRetrieverContract.verify(fixture);
    }

    /**
     * 全部知识检索实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "LocalLexicalRetrieverAdapter（降级实现）",
                        localLexicalFixture()),
                Arguments.of(
                        "InMemoryRetrieverAdapter（降级实现 · 向量模式）",
                        inMemoryFixture()),
                Arguments.of(
                        "HttpRetrievalAdapter（生产实现）",
                        httpFixture()),
                Arguments.of(
                        "ChromaRetrieverAdapter（生产实现 · 向量库协议）",
                        chromaFixture()));
    }

    /**
     * 构造内存向量实现的数据夹具。
     *
     * @return 数据夹具
     */
    private static KnowledgeRetrieverContract.Fixture inMemoryFixture() {
        InMemoryRetrieverAdapter populated = new InMemoryRetrieverAdapter(VECTOR_DIMENSION);
        populated.put(KnowledgeRetrieverContract.KNOWLEDGE_ID,
                RetrievalHit.of("contract-source", 0.9d, KnowledgeRetrieverContract.SNIPPET_TEXT));
        return new KnowledgeRetrieverContract.Fixture(
                populated, new InMemoryRetrieverAdapter(VECTOR_DIMENSION));
    }

    /**
     * 构造本地词法实现的数据夹具。
     *
     * @return 数据夹具
     */
    private static KnowledgeRetrieverContract.Fixture localLexicalFixture() {
        LocalLexicalRetrieverAdapter populated = new LocalLexicalRetrieverAdapter();
        populated.put(KnowledgeRetrieverContract.KNOWLEDGE_ID,
                RetrievalHit.of("contract-source", 0.9d, KnowledgeRetrieverContract.SNIPPET_TEXT));
        return new KnowledgeRetrieverContract.Fixture(
                populated, new LocalLexicalRetrieverAdapter());
    }

    /**
     * 构造 HTTP 实现的数据夹具。
     *
     * @return 数据夹具
     */
    private static KnowledgeRetrieverContract.Fixture httpFixture() {
        return new KnowledgeRetrieverContract.Fixture(
                new HttpRetrievalAdapter(new FixedDocumentClient(), VECTOR_DIMENSION),
                new HttpRetrievalAdapter(new EmptyDocumentClient(), VECTOR_DIMENSION));
    }

    /**
     * 构造 Chroma 实现的数据夹具。
     *
     * <p><b>数据准备方式</b>：写入一段已知文档到桩服务端，
     * 再用一个「干净实例」作为对照 —— 对照实例与已写入实例指向<b>同一套集合</b>，
     * 因此「干净」指的是<b>适配器自身没有本地缓存</b>，而不是「服务端没有数据」。
     *
     * @return 数据夹具
     */
    private KnowledgeRetrieverContract.Fixture chromaFixture() {
        ChromaRetrieverAdapter populated = ChromaFakeServer.adapterFor(
                chromaServer.baseUri(), VECTOR_DIMENSION);
        populated.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument(
                        "contract-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT,
                        Map.of())));
        ChromaRetrieverAdapter clean = ChromaFakeServer.adapterFor(
                chromaServer.baseUri(), VECTOR_DIMENSION);
        return new KnowledgeRetrieverContract.Fixture(populated, clean);
    }

    /**
     * 返回固定文档的假检索服务客户端 —— 模拟「服务端有一篇已知文档」。
     *
     * <p><b>为什么可以拿假客户端</b>：
     * 契约断言的对象是<b>适配器把服务响应翻译成检索命中</b>这段逻辑，
     * 而不是服务端的检索质量。
     * 服务端的检索质量由它自己的测试负责。
     */
    private static final class FixedDocumentClient implements KnowledgeServiceClient {

        @Override
        public void index(String knowledgeId, Map<String, Object> document) {
            throw new UnsupportedOperationException("检索端口的契约测试不涉及写入");
        }

        @Override
        public List<Map<String, Object>> search(String knowledgeId, String query, int topK) {
            List<Map<String, Object>> documents = new ArrayList<>();
            if (!KnowledgeRetrieverContract.KNOWLEDGE_ID.equals(knowledgeId)) {
                return documents;
            }
            documents.add(Map.of(
                    "source_id", "contract-source",
                    "content", KnowledgeRetrieverContract.SNIPPET_TEXT,
                    "score", 0.9d));
            return documents;
        }

        @Override
        public List<String> listSourceIds(String knowledgeId) {
            return List.of("contract-source");
        }
    }

    /**
     * 返回空结果的假检索服务客户端 —— 用于「干净实例」断言。
     */
    private static final class EmptyDocumentClient implements KnowledgeServiceClient {

        @Override
        public void index(String knowledgeId, Map<String, Object> document) {
            throw new UnsupportedOperationException("检索端口的契约测试不涉及写入");
        }

        @Override
        public List<Map<String, Object>> search(String knowledgeId, String query, int topK) {
            return List.of();
        }

        @Override
        public List<String> listSourceIds(String knowledgeId) {
            return List.of();
        }
    }
}
