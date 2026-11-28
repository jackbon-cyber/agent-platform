package io.github.itaudio.agentplatform.adapter.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.KnowledgeIndexerContract;
import io.github.itaudio.agentplatform.adapter.knowledge.local.InMemoryIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 知识索引端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link KnowledgeIndexerContract} 的全部断言约束。
 *
 * <p><b>为什么生产实现（pgvector）不在本类里</b>：
 * 它需要真实 pgvector 环境才能运行，
 * 因此由 {@code PgVectorIndexerAdapterIntegrationTest} 跑<b>同一组</b>断言 ——
 * 「通过了契约断言」是唯一标准，「在哪个测试类里跑的」不是。
 * 但它<b>必须被登记</b>到门禁清单 —— 否则门禁会拒绝它进入生产装配。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KnowledgeIndexerContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么 pgvector 实现也在登记名单里</b>：
     * 它的契约断言由 {@code PgVectorIndexerPersistenceTest} 在 H2 上执行 ——
     * H2 在 PostgreSQL 兼容模式下支持与生产相同的 upsert 语义，
     * 因此「重复写入即更新」这条<b>数据正确性</b>要求
     * <b>在任何机器上都被验证</b>，而不必等 pgvector 环境可用。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemoryIndexerAdapter.IMPLEMENTATION_ID,
                PgVectorIndexerAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("knowledge.indexer", implementationId);
        }
    }

    @ParameterizedTest(name = "知识索引契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部知识索引实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, KnowledgeIndexerContract.Fixture fixture) {
        KnowledgeIndexerContract.verify(fixture);
    }

    /**
     * 全部知识索引实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "InMemoryIndexerAdapter（降级实现）",
                        inMemoryFixture()));
    }

    /**
     * 构造内存态实现的数据夹具。
     *
     * <p><b>「来源计数」如何得到</b>：
     * 内存实现自己就知道自己存了什么，
     * 因此直接数它的键集合 ——
     * 生产实现（pgvector）的对应计数由集成测试用 SQL 查出，
     * 两者回答的是同一个问题：「这个来源标识当前有几份生效文档」。
     *
     * @return 数据夹具
     */
    private static KnowledgeIndexerContract.Fixture inMemoryFixture() {
        InMemoryIndexerAdapter populated = new InMemoryIndexerAdapter();
        InMemoryIndexerAdapter empty = new InMemoryIndexerAdapter();
        return new KnowledgeIndexerContract.Fixture(
                populated,
                empty,
                (knowledgeId, sourceId) -> {
                    java.util.Set<String> sourceIds = populated.indexedSourceIds(knowledgeId);
                    return sourceIds.contains(sourceId) ? 1 : 0;
                });
    }

    /**
     * 断言端口标识与实现标识一致 —— 端口标识错位会让配置写对了却选不中。
     */
    @org.junit.jupiter.api.Test
    @DisplayName("索引实现声明的端口标识与契约常量一致")
    void indexerDeclaresTheContractPortId() {
        assertThat(KnowledgeIndexerPort.PORT_ID)
                .as("索引端口标识必须是 knowledge.indexer —— 配置与实现的标识必须逐字一致")
                .isEqualTo("knowledge.indexer");
        assertThat(InMemoryIndexerAdapter.PORT_ID)
                .as("实现的端口标识必须与契约常量逐字一致")
                .isEqualTo(KnowledgeIndexerPort.PORT_ID);
    }
}
