package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import java.util.List;

/**
 * 溯源端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：由参数化运行器把各实现逐个喂进来执行。
 *
 * <p><b>为什么映射必须双向可查是契约的一部分</b>：
 * 正向（状态 → 证据）回答「这条判断是从哪句话得出的」，
 * 反向（证据 → 状态）回答「这句原始对话支撑了哪些判断」。
 * 只做单向的映射，原始对话被删除后，
 * 依赖它的状态就会变成指向不存在事件的<b>悬空引用</b> ——
 * 而悬空引用是必然结果而不是意外。
 */
public final class ProvenanceContract {

    /** 契约断言使用的状态标识。 */
    public static final String STATE_ID = "contract.state";

    /** 契约断言使用的另一状态标识。 */
    public static final String OTHER_STATE_ID = "contract.other-state";

    /** 契约断言使用的证据标识。 */
    public static final String EVIDENCE_ID = "contract.evidence";

    /** 契约断言使用的另一证据标识。 */
    public static final String OTHER_EVIDENCE_ID = "contract.other-evidence";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private ProvenanceContract() {
    }

    /**
     * 执行全部溯源契约断言。
     *
     * @param fixture 被测实现的数据夹具；不可为 {@code null}
     */
    public static void verify(Fixture fixture) {
        assertThat(fixture).as("数据夹具不能为空").isNotNull();
        linkIsQueryableFromBothSides(fixture);
        unlinkRemovesDanglingReferences(fixture);
        multipleEvidencePerState(fixture);
    }

    /**
     * 登记的溯源关系必须能双向查到。
     *
     * @param fixture 数据夹具
     */
    public static void linkIsQueryableFromBothSides(Fixture fixture) {
        ProvenancePort provenance = fixture.provenance();

        provenance.link(STATE_ID, EVIDENCE_ID);

        assertThat(provenance.evidenceIdsOf(STATE_ID))
                .as("正向查询必须返回支撑该状态的证据")
                .contains(EVIDENCE_ID);
        assertThat(provenance.stateIdsOf(EVIDENCE_ID))
                .as("反向查询必须返回依赖该证据的状态")
                .contains(STATE_ID);
    }

    /**
     * 解除溯源关系后，两个方向的查询都不得再命中该证据。
     *
     * @param fixture 数据夹具
     */
    public static void unlinkRemovesDanglingReferences(Fixture fixture) {
        ProvenancePort provenance = fixture.provenance();
        provenance.link(STATE_ID, EVIDENCE_ID);

        provenance.unlink(EVIDENCE_ID);

        assertThat(provenance.evidenceIdsOf(STATE_ID))
                .as("解除后正向查询不得再命中该证据")
                .doesNotContain(EVIDENCE_ID);
        assertThat(provenance.stateIdsOf(EVIDENCE_ID))
                .as("解除后反向查询不得再命中该证据 —— 否则留下指向不存在事件的悬空引用")
                .doesNotContain(EVIDENCE_ID);
    }

    /**
     * 一条状态可以有多条支撑证据。
     *
     * @param fixture 数据夹具
     */
    public static void multipleEvidencePerState(Fixture fixture) {
        ProvenancePort provenance = fixture.provenance();

        provenance.link(STATE_ID, EVIDENCE_ID);
        provenance.link(STATE_ID, OTHER_EVIDENCE_ID);

        assertThat(provenance.evidenceIdsOf(STATE_ID))
                .as("一条状态可以由多条证据支撑")
                .hasSize(2)
                .contains(EVIDENCE_ID, OTHER_EVIDENCE_ID);
    }

    /**
     * 数据夹具 —— 为某个实现提供「已登记溯源关系的溯源存储」。
     *
     * @param provenance 溯源存储
     */
    public record Fixture(ProvenancePort provenance) {

        /**
         * 返回溯源存储。
         *
         * @return 溯源存储
         */
        public List<String> evidenceIdsOf(String stateId) {
            return provenance.evidenceIdsOf(stateId);
        }
    }
}
