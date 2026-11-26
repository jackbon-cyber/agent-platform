package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 知识检索端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：由参数化运行器把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束 ——
 * 这是 spec「同一端口的多个实现通过同一组契约测试」的结构性兑现。
 *
 * <p><b>为什么断言与「怎么塞数据」分开</b>：
 * 检索端口是<b>只读</b>的 —— 写入由索引端口承担。
 * 于是「造一批已知数据」这件事<b>必然</b>是实现相关的：
 * 本地词法实现靠登记片段，HTTP 实现靠一个返回固定文档的假服务端。
 * 若把塞数据也写进断言，就会出现两种失败：
 * 要么断言被迫依赖非端口方法（实现无关性破功），
 * 要么每个实现各写一遍断言（复制漂移，套件名存实亡）。
 * 因此本套件把断言留在这里（<b>只写一份</b>），
 * 把「怎么塞数据」交给 {@link Fixture}（<b>各实现各一份</b>）——
 * 数据准备本就随实现而变，断言不该跟着变。
 *
 * <p><b>本套件只断言「结构」，不断言「具体内容」</b>：
 * 不同检索后端返回的片段文本必然不同，
 * 断言具体文本等于把契约绑死在某个实现上。
 */
public final class KnowledgeRetrieverContract {

    /** 契约断言使用的知识库标识。 */
    public static final String KNOWLEDGE_ID = "contract.knowledge";

    /** 契约断言使用的另一知识库标识 —— 用于验证知识库隔离。 */
    public static final String OTHER_KNOWLEDGE_ID = "contract.other-knowledge";

    /** 契约断言使用的查询文本。 */
    public static final String QUERY_TEXT = "契约测试查询词";

    /** 契约断言使用的命中片段文本。 */
    public static final String SNIPPET_TEXT = "契约测试命中片段";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private KnowledgeRetrieverContract() {
    }

    /**
     * 执行全部知识检索契约断言。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        hitsCarryTraceableSourceIds(fixture);
        topKLimitIsRespected(fixture);
        hitsAreOrderedByDescendingScore(fixture);
        otherKnowledgeBaseIsNotVisible(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        nullQueryIsRejected(fixture);
    }

    /**
     * 命中必须携带<b>可溯源</b>的来源标识。
     *
     * <p><b>为什么这是契约的硬要求</b>：
     * 检索结果会被智能体引用到给用户的答案里。
     * 没有来源标识，答案里的每句话都无法回溯到具体来源 ——
     * 「答案对不对」就变成无法验证的事。
     *
     * @param fixture 数据夹具
     */
    public static void hitsCarryTraceableSourceIds(Fixture fixture) {
        List<RetrievalHit> hits = fixture.populatedRetriever().retrieve(
                RetrievalQuery.of(KNOWLEDGE_ID, SNIPPET_TEXT, 10, RetrievalMode.KEYWORD));

        assertThat(hits)
                .as("检索必须命中已知片段")
                .isNotEmpty();
        assertThat(hits.get(0).sourceId())
                .as("命中必须携带可溯源的来源标识 —— 否则答案无从验证")
                .isNotBlank();
    }

    /**
     * 返回条数不得超过上限。
     *
     * @param fixture 数据夹具
     */
    public static void topKLimitIsRespected(Fixture fixture) {
        List<RetrievalHit> hits = fixture.populatedRetriever().retrieve(
                RetrievalQuery.of(KNOWLEDGE_ID, SNIPPET_TEXT, 2, RetrievalMode.KEYWORD));

        assertThat(hits)
                .as("返回条数不得超过上限 —— 上限必须真生效")
                .hasSizeLessThanOrEqualTo(2);
    }

    /**
     * 命中按相关度<b>降序</b>返回。
     *
     * <p><b>为什么顺序是契约的一部分</b>：
     * 调用方默认取前若干条作为答案依据 ——
     * 若实现返回的是升序，答案就会以最不相关的片段开头。
     *
     * @param fixture 数据夹具
     */
    public static void hitsAreOrderedByDescendingScore(Fixture fixture) {
        List<RetrievalHit> hits = fixture.populatedRetriever().retrieve(
                RetrievalQuery.of(KNOWLEDGE_ID, SNIPPET_TEXT, 10, RetrievalMode.KEYWORD));

        assertThat(hits)
                .as("命中必须按相关度降序返回")
                .isSortedAccordingTo((left, right) -> Double.compare(right.score(), left.score()));
    }

    /**
     * 一个知识库的内容<b>不得</b>出现在另一个知识库的检索结果里。
     *
     * @param fixture 数据夹具
     */
    public static void otherKnowledgeBaseIsNotVisible(Fixture fixture) {
        List<RetrievalHit> hits = fixture.populatedRetriever().retrieve(
                RetrievalQuery.of(OTHER_KNOWLEDGE_ID, SNIPPET_TEXT, 10, RetrievalMode.KEYWORD));

        assertThat(hits)
                .as("别的知识库的片段不得出现在本知识库的检索结果里 —— 知识库隔离是硬要求")
                .isEmpty();
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param fixture 数据夹具
     */
    public static void degradationStateIsDeclared(Fixture fixture) {
        String degraded = fixture.emptyRetriever().capability()
                .attribute(KnowledgeRetrieverPort.DEGRADED)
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
     * <p><b>为什么这条断言在套件里而不在某个实现的测试里</b>：
     * 「降级实现谎报向量维度」会让装配期的维度校验<b>通过</b>，
     * 而运行期检索出来的全是噪声 ——
     * 那是最难排查的一类问题：校验通过、服务正常、结果全错。
     * 这条约束与实现无关，只能写在与实现无关的套件里。
     *
     * @param fixture 数据夹具
     */
    public static void degradedImplementationsMustNotDeclareVectorDimension(Fixture fixture) {
        KnowledgeRetrieverPort retriever = fixture.emptyRetriever();
        boolean degraded = Boolean.parseBoolean(retriever.capability()
                .attribute(KnowledgeRetrieverPort.DEGRADED)
                .orElse("false"));
        boolean declaresDimension = retriever.capability()
                .declares(PortCapability.VECTOR_DIMENSION);

        assertThat(degraded && declaresDimension)
                .as("降级实现不得声明向量维度 —— 谎报会让装配期维度校验通过却与运行期行为相反")
                .isFalse();
    }

    /**
     * 空查询被拒绝。
     *
     * @param fixture 数据夹具
     */
    public static void nullQueryIsRejected(Fixture fixture) {
        KnowledgeRetrieverPort retriever = fixture.emptyRetriever();

        assertThatThrownBy(() -> retriever.retrieve(null))
                .as("空查询必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 数据夹具 —— 为某个实现提供「已知数据的检索器」与「空检索器」。
     *
     * <p><b>为什么是两个检索器</b>：
     * 「知识库之间互不可见」这类断言只有在<b>干净</b>的实例上才成立 ——
     * 若与数据断言共用一个实例，先前登记的片段会残留到后续断言里，
     * 使契约结果依赖于断言执行顺序 —— 那不是契约，是巧合。
     *
     * @param populatedRetriever 已登记已知片段的检索器
     * @param emptyRetriever     不含任何片段的检索器
     */
    public record Fixture(
            KnowledgeRetrieverPort populatedRetriever,
            KnowledgeRetrieverPort emptyRetriever) {
    }
}
