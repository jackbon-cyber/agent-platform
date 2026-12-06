package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 心智状态端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：由参数化运行器把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束 ——
 * 这是「同一端口的多个实现通过同一组契约测试」的结构性兑现。
 *
 * <p><b>为什么每条断言用<b>各自独立的作用域</b></b>：
 * 持久化实现（pgvector）在断言之间<b>共享同一个数据库</b>，
 * 而内存实现每次都是全新实例。
 * 若各条断言共用同一个作用域，前一条断言写入的状态就会出现在后一条断言的
 * 「必须为空」检查里 —— 于是契约结果会<b>取决于断言执行顺序</b>，
 * 而且换个实现顺序就换个结果，那不是契约，是巧合。
 * 用独立作用域后，每条断言只受自己的写入影响，与实现是否持久化无关。
 *
 * <p><b>为什么「重复写入必须是更新」是契约的一部分</b>：
 * 状态的幂等键是<b>语义指纹</b>（维度 + 归一化取值），不是调用方给的标识 ——
 * 提炼流程是幂等重试的常态，同一条判断被提炼两次必须只对应一份生效状态，
 * 否则「哪条才是当前的」无从判断。
 *
 * <p><b>为什么「归档不删除」是契约的一部分</b>：
 * 更新策略是「覆盖当前取值 + 归档旧取值」。
 * 归档若退化为删除，「当初为什么这么判断」就再也回答不了 ——
 * 而这条历史正是纠正与审计的依据。
 */
public final class MindStateContract {

    /** 契约断言使用的维度标签 —— 情绪维度。 */
    public static final String DIMENSION = MindStateDimension.EMOTION.label();

    /** 契约断言使用的另一维度标签 —— 偏好维度。 */
    public static final String OTHER_DIMENSION = MindStateDimension.PREFERENCE.label();

    /** 契约断言使用的状态取值。 */
    public static final String VALUE = "近期焦虑";

    /** 契约断言使用的另一状态取值。 */
    public static final String OTHER_VALUE = "情绪平稳";

    /** 契约断言使用的状态标识。 */
    public static final String STATE_ID = "contract.state";

    /** 契约断言使用的另一状态标识。 */
    public static final String OTHER_STATE_ID = "contract.other-state";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private MindStateContract() {
    }

    /**
     * 执行全部心智状态契约断言。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        stateIsRetrievableByDimension(fixture);
        repeatedUpsertUpdatesInsteadOfDuplicating(fixture);
        archivedStateIsStillTraceable(fixture);
        correctedStateIsMarked(fixture);
        deleteRemovesAllStates(fixture);
        degradationStateIsDeclared(fixture);
        degradedImplementationsMustNotDeclareVectorDimension(fixture);
        unknownDimensionLabelIsRejected(fixture);
    }

    /**
     * 未知维度标签必须<b>显式失败</b>，不得返回空列表冒充「该维度无记录」。
     *
     * <p><b>为什么这是契约的一部分</b>：
     * 空列表与「标签写错了」在调用方眼里<b>长得一模一样</b> ——
     * 调用方无法区分「这个维度真的没有状态」与「我拼错了维度名」，
     * 于是拼错的一方会静静地把状态当成不存在，
     * 而分组失效是<b>静默</b>的。
     * 抛出来则让拼错<b>当场暴露</b>。
     *
     * <p>实现必须经 {@link MindStateDimension#fromLabel(String)} 解析标签，
     * 未知标签即抛 {@link IllegalArgumentException}。
     *
     * @param fixture 数据夹具
     */
    public static void unknownDimensionLabelIsRejected(Fixture fixture) {
        MindStatePort store = fixture.empty();

        assertThatThrownBy(() -> store.byDimension("EMOTION"))
                .as("未知维度标签必须显式失败 —— 不得返回空列表冒充「该维度无记录」")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.byDimension(" "))
                .as("空白维度标签必须显式失败")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 写入的状态必须能按维度查到，且不得混进其它维度的状态。
     *
     * @param fixture 数据夹具
     */
    public static void stateIsRetrievableByDimension(Fixture fixture) {
        MindStatePort store = fixture.populated();

        store.upsert(state(STATE_ID, DIMENSION, VALUE));
        store.upsert(state(OTHER_STATE_ID, OTHER_DIMENSION, OTHER_VALUE));

        List<MindStateRecord> found = store.byDimension(DIMENSION);

        assertThat(found)
                .as("按维度查询必须命中该维度的状态")
                .extracting(MindStateRecord::id)
                .contains(STATE_ID);
        assertThat(found)
                .as("按维度查询不得混入其它维度的状态 —— 分组失效是静默的")
                .extracting(MindStateRecord::dimension)
                .containsOnly(DIMENSION);
    }

    /**
     * 同一标识重复写入必须<b>更新</b>而非新增副本，且取值为最后一次写入的值。
     *
     * @param fixture 数据夹具
     */
    public static void repeatedUpsertUpdatesInsteadOfDuplicating(Fixture fixture) {
        MindStatePort store = fixture.populated();

        store.upsert(state(STATE_ID, DIMENSION, VALUE));
        store.upsert(state(STATE_ID, DIMENSION, OTHER_VALUE));

        List<MindStateRecord> found = store.byDimension(DIMENSION);

        assertThat(found)
                .as("同一标识重复写入必须只保留一份活跃状态 —— 否则「哪条才是当前的」无从判断")
                .hasSize(1);
        assertThat(found.get(0).value())
                .as("重复写入必须更新为新取值 —— 旧取值应被归档而非被覆盖掉后无从追溯")
                .isEqualTo(OTHER_VALUE);
    }

    /**
     * 归档后的状态仍必须可追溯 —— 归档不是删除。
     *
     * @param fixture 数据夹具
     */
    public static void archivedStateIsStillTraceable(Fixture fixture) {
        MindStatePort store = fixture.populated();
        store.upsert(state(STATE_ID, DIMENSION, VALUE));

        boolean archived = store.archive(STATE_ID);

        assertThat(archived)
                .as("归档必须报告确实归档了一条状态")
                .isTrue();
        assertThat(store.byDimension(DIMENSION))
                .as("归档后的状态必须退出活跃查询集")
                .extracting(MindStateRecord::id)
                .doesNotContain(STATE_ID);
        assertThat(store.archived(10))
                .as("归档后的状态必须仍可被回查 —— 否则「当初为什么这么判断」再也回答不了")
                .extracting(MindStateRecord::id)
                .contains(STATE_ID);
    }

    /**
     * 纠正后的状态必须被标记为已纠正。
     *
     * @param fixture 数据夹具
     */
    public static void correctedStateIsMarked(Fixture fixture) {
        MindStatePort store = fixture.populated();
        store.upsert(state(STATE_ID, DIMENSION, VALUE));

        boolean corrected = store.correct(STATE_ID, "user");

        assertThat(corrected)
                .as("纠正必须报告确实纠正了一条状态")
                .isTrue();
        assertThat(store.find(STATE_ID))
                .as("纠正后的状态必须仍可读")
                .isPresent();
        assertThat(store.find(STATE_ID).orElseThrow().corrected())
                .as("纠正后的状态必须被标记 —— 没有标记，错误判断会继续以同样的可信度被采信")
                .isTrue();
    }

    /**
     * 删除必须清空当前作用域下的全部状态。
     *
     * @param fixture 数据夹具
     */
    public static void deleteRemovesAllStates(Fixture fixture) {
        MindStatePort store = fixture.populated();
        store.upsert(state(STATE_ID, DIMENSION, VALUE));
        store.upsert(state(OTHER_STATE_ID, DIMENSION, OTHER_VALUE));

        boolean deleted = store.deleteAll();

        assertThat(deleted)
                .as("删除必须报告确实删除了状态")
                .isTrue();
        assertThat(store.byDimension(DIMENSION))
                .as("删除后当前作用域下不得残留任何状态")
                .isEmpty();
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param fixture 数据夹具
     */
    public static void degradationStateIsDeclared(Fixture fixture) {
        String degraded = fixture.empty().capability()
                .attribute(MindStatePort.DEGRADED)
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
        MindStatePort store = fixture.empty();
        boolean degraded = Boolean.parseBoolean(store.capability()
                .attribute(MindStatePort.DEGRADED)
                .orElse("false"));
        boolean declaresDimension = store.capability()
                .declares(PortCapability.VECTOR_DIMENSION);

        assertThat(degraded && declaresDimension)
                .as("降级实现不得声明向量维度 —— 谎报会让装配期维度校验通过却与运行期行为相反")
                .isFalse();
    }

    /**
     * 构造一条契约状态记录。
     *
     * @param id        状态标识
     * @param dimension 维度标签
     * @param value     状态取值
     * @return 状态记录
     */
    public static MindStateRecord state(String id, String dimension, String value) {
        return new MindStateRecord(id, null, null, dimension, value, 0.8d,
                java.time.Instant.parse("2026-12-05T00:00:00Z"), false);
    }

    /**
     * 数据夹具 —— 为某个实现提供「已知状态的存储」与「空存储」。
     *
     * @param populated 已写入已知状态的存储
     * @param empty     不含任何状态的存储
     */
    public record Fixture(MindStatePort populated, MindStatePort empty) {
    }
}
