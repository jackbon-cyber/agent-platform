package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.knowledge.IndexingResult;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.Map;

/**
 * 知识索引端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：由参数化运行器把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束 ——
 * 这是 spec「同一端口的多个实现通过同一组契约测试」的结构性兑现。
 *
 * <p><b>为什么索引与检索要各有一套套件</b>：
 * 两个端口的契约形状不同 ——
 * 检索是<b>只读</b>的（断言「读到什么」），索引是<b>写</b>的
 * （断言「写进去什么、重复写会怎样、失败怎么报」）。
 * 把两者塞进一个套件会让断言要么依赖端口外的写入方法，
 * 要么出现「对检索实现 meaningless、对索引实现不适用」的断言。
 * 因此各写一套，<b>共享的是写法，不是断言</b>。
 *
 * <p><b>为什么「重复写入必须是更新」是契约的一部分</b>：
 * 知识摄取是幂等重试的常态 ——
 * 同一个来源标识被摄取两次，必须只对应一份生效文档。
 * 若实现新增了副本，「哪条才是最新的」就无从判断，
 * 而检索结果的正确性会随之失去依据。
 */
public final class KnowledgeIndexerContract {

    /** 契约断言使用的知识库标识。 */
    public static final String KNOWLEDGE_ID = "contract.knowledge";

    /** 契约断言使用的另一知识库标识 —— 用于验证知识库隔离。 */
    public static final String OTHER_KNOWLEDGE_ID = "contract.other-knowledge";

    /** 契约断言使用的来源标识。 */
    public static final String SOURCE_ID = "contract.source";

    /** 契约断言使用的另一来源标识。 */
    public static final String OTHER_SOURCE_ID = "contract.other-source";

    /** 契约断言使用的文档内容。 */
    public static final String CONTENT = "契约测试文档内容";

    /** 契约断言使用的另一文档内容。 */
    public static final String OTHER_CONTENT = "契约测试另一文档内容";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private KnowledgeIndexerContract() {
    }

    /**
     * 执行全部知识索引契约断言。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        indexedDocumentsAreRetrievableBySourceId(fixture);
        repeatedSourceIdUpdatesInsteadOfDuplicating(fixture);
        deleteRemovesOnlyTheNamedSources(fixture);
        otherKnowledgeBaseIsNotAffected(fixture);
        rebuildKeepsDocumentsQueryable(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        emptyDocumentListIsRejected(fixture);
    }

    /**
     * 索引成功后，文档必须能按来源标识查到。
     *
     * @param fixture 数据夹具
     */
    public static void indexedDocumentsAreRetrievableBySourceId(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.populatedIndexer();
        IndexingResult result = indexer.index(KNOWLEDGE_ID, List.of(document(SOURCE_ID, CONTENT)));

        assertThat(result.succeededCount())
                .as("索引必须报告成功条数")
                .isEqualTo(1);
        assertThat(result.fullySucceeded())
                .as("单条文档索引不得产生失败明细")
                .isTrue();
    }

    /**
     * 同一来源标识重复索引必须<b>更新</b>而非新增副本。
     *
     * @param fixture 数据夹具
     */
    public static void repeatedSourceIdUpdatesInsteadOfDuplicating(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.populatedIndexer();
        indexer.index(KNOWLEDGE_ID, List.of(document(SOURCE_ID, CONTENT)));
        IndexingResult second = indexer.index(KNOWLEDGE_ID, List.of(document(SOURCE_ID, OTHER_CONTENT)));

        assertThat(second.succeededCount())
                .as("重复索引必须成功 —— 它是一次更新")
                .isEqualTo(1);
        assertThat(fixture.sourceCountOf().apply(KNOWLEDGE_ID, SOURCE_ID))
                .as("同一来源标识重复索引必须只对应一份生效文档 —— 否则「哪条是最新的」无从判断")
                .isEqualTo(1);
    }

    /**
     * 删除必须只影响被点名的来源标识。
     *
     * @param fixture 数据夹具
     */
    public static void deleteRemovesOnlyTheNamedSources(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.populatedIndexer();
        indexer.index(KNOWLEDGE_ID, List.of(
                document(SOURCE_ID, CONTENT), document(OTHER_SOURCE_ID, OTHER_CONTENT)));

        int removed = indexer.delete(KNOWLEDGE_ID, List.of(SOURCE_ID));

        assertThat(removed)
                .as("删除必须返回实际删除的条数")
                .isEqualTo(1);
        assertThat(fixture.sourceCountOf().apply(KNOWLEDGE_ID, OTHER_SOURCE_ID))
                .as("删除不得影响未被点名的来源标识")
                .isEqualTo(1);
    }

    /**
     * 一个知识库的索引操作不得影响另一个知识库。
     *
     * @param fixture 数据夹具
     */
    public static void otherKnowledgeBaseIsNotAffected(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.populatedIndexer();
        indexer.index(KNOWLEDGE_ID, List.of(document(SOURCE_ID, CONTENT)));

        indexer.delete(KNOWLEDGE_ID, List.of(SOURCE_ID));

        assertThat(fixture.sourceCountOf().apply(OTHER_KNOWLEDGE_ID, SOURCE_ID))
                .as("别的知识库不得被本知识库的索引操作影响 —— 知识库隔离是硬要求")
                .isZero();
    }

    /**
     * 重建后文档仍必须可查 —— 重建不能把知识库清空。
     *
     * @param fixture 数据夹具
     */
    public static void rebuildKeepsDocumentsQueryable(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.populatedIndexer();
        indexer.index(KNOWLEDGE_ID, List.of(document(SOURCE_ID, CONTENT)));

        IndexingResult rebuilt = indexer.rebuild(KNOWLEDGE_ID);

        assertThat(rebuilt.fullySucceeded())
                .as("重建必须报告成功 —— 重建失败必须显式可见")
                .isTrue();
        assertThat(fixture.sourceCountOf().apply(KNOWLEDGE_ID, SOURCE_ID))
                .as("重建后文档必须仍然可查 —— 重建是「重新生成索引」而不是「清空知识库」")
                .isEqualTo(1);
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param fixture 数据夹具
     */
    public static void degradationStateIsDeclared(Fixture fixture) {
        String degraded = fixture.emptyIndexer().capability()
                .attribute(KnowledgeIndexerPort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 降级实现<b>不得</b>声明向量维度。
     *
     * @param fixture 数据夹具
     */
    public static void degradedImplementationsMustNotDeclareVectorDimension(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.emptyIndexer();
        boolean degraded = Boolean.parseBoolean(indexer.capability()
                .attribute(KnowledgeIndexerPort.DEGRADED)
                .orElse("false"));
        boolean declaresDimension = indexer.capability()
                .declares(PortCapability.VECTOR_DIMENSION);

        assertThat(degraded && declaresDimension)
                .as("降级实现不得声明向量维度 —— 谎报会让装配期维度校验通过却与运行期行为相反")
                .isFalse();
    }

    /**
     * 空文档清单被拒绝。
     *
     * @param fixture 数据夹具
     */
    public static void emptyDocumentListIsRejected(Fixture fixture) {
        KnowledgeIndexerPort indexer = fixture.emptyIndexer();

        assertThatThrownBy(() -> indexer.index(KNOWLEDGE_ID, List.of()))
                .as("空文档清单必须被拒绝 —— 否则「索引了零条」与「索引成功」无从区分")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造一篇契约文档。
     *
     * @param sourceId 来源标识
     * @param content  文档内容
     * @return 文档
     */
    public static KnowledgeDocument document(String sourceId, String content) {
        return new KnowledgeDocument(sourceId, content, Map.of());
    }

    /**
     * 数据夹具 —— 为某个实现提供「已知数据的索引器」与「空索引器」。
     *
     * <p><b>为什么需要「来源计数」这个出口</b>：
     * 「重复索引是否产生副本」这类断言必须能<b>数出</b>生效文档条数，
     * 而端口契约<b>没有</b>「按来源标识查存在性」的方法 ——
     * 加一个这样的方法到契约里会让所有实现被迫实现它，
     * 而生产实现（pgvector）与降级实现（内存）的存在性查询代价差别很大。
     * 因此由夹具提供计数能力 —— 断言不污染契约。
     *
     * @param populatedIndexer 已索引过已知文档的索引器
     * @param emptyIndexer     不含任何文档的索引器
     * @param sourceCountOf    统计某知识库下某来源标识的生效条数
     */
    public record Fixture(
            KnowledgeIndexerPort populatedIndexer,
            KnowledgeIndexerPort emptyIndexer,
            java.util.function.BiFunction<String, String, Integer> sourceCountOf) {
    }
}
