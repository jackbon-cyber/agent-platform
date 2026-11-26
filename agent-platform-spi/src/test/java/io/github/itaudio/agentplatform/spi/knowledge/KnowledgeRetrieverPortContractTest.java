package io.github.itaudio.agentplatform.spi.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 知识检索端口的契约级守护。
 *
 * <p><b>为什么在 SPI 层守护</b>：
 * 契约的形状（查询对象、命中对象、检索模式）
 * 是<b>定义</b>在 SPI 的 —— 它的守护就必须在 SPI。
 */
class KnowledgeRetrieverPortContractTest {

    /**
     * 检索查询拒绝非法字段 —— 非法查询必须在构造期就炸。
     *
     * <p><b>为什么在构造期就拒绝</b>：
     * 查询对象一旦非法，报错点越早越好 ——
     * 让它在构造时炸，比让它流到检索实现里再炸更容易定位。
     */
    @Test
    @DisplayName("检索查询拒绝空知识库标识、空文本与非正上限")
    void retrievalQueryRejectsInvalidFields() {
        assertThatThrownBy(() -> RetrievalQuery.of(" ", "查询", 5, RetrievalMode.VECTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetrievalQuery.of("kb", "  ", 5, RetrievalMode.VECTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetrievalQuery.of("kb", "查询", 0, RetrievalMode.VECTOR))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetrievalQuery.of("kb", "查询", -1, RetrievalMode.VECTOR))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 检索查询缺省检索模式与过滤条件 —— 缺省必须显式确定，不能是 null。
     */
    @Test
    @DisplayName("检索查询缺省检索模式与过滤条件")
    void retrievalQueryAppliesDefaults() {
        RetrievalQuery query = new RetrievalQuery("kb", "查询", 5, null, null);

        assertThat(query.mode())
                .as("缺省检索模式必须确定 —— null 会让实现各自解释")
                .isEqualTo(RetrievalMode.HYBRID);
        assertThat(query.filters())
                .as("缺省过滤条件为空映射 —— null 会让实现各自判断")
                .isEmpty();
    }

    /**
     * 过滤条件必须被冻结 —— 否则调用方事后修改会静默改变查询语义。
     */
    @Test
    @DisplayName("检索查询的过滤条件被冻结")
    void retrievalQueryFreezesFilters() {
        Map<String, String> mutable = new java.util.HashMap<>(4);
        mutable.put("kind", "manual");

        RetrievalQuery query = new RetrievalQuery("kb", "查询", 5, RetrievalMode.FILTERED, mutable);

        mutable.put("kind", "auto");

        assertThat(query.filters())
                .as("过滤条件必须在构造时冻结 —— 事后修改不得改变已构造的查询")
                .containsEntry("kind", "manual");
    }

    /**
     * 检索命中必须携带<b>可溯源</b>的来源标识。
     *
     * <p><b>为什么这是硬要求</b>：
     * 检索结果会被智能体引用到给用户的答案里。
     * 没有来源标识，答案里的每句话都无法回溯到具体来源 ——
     * 「答案对不对」就变成无法验证的事。
     */
    @Test
    @DisplayName("检索命中拒绝空来源标识")
    void retrievalHitRejectsBlankSourceId() {
        assertThatThrownBy(() -> RetrievalHit.of(" ", 0.5d, "片段"))
                .as("命中必须可溯源 —— 空来源标识被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 检索命中的元数据必须被冻结。
     */
    @Test
    @DisplayName("检索命中的元数据被冻结")
    void retrievalHitFreezesMetadata() {
        Map<String, String> mutable = new java.util.HashMap<>(4);
        mutable.put("page", "1");

        RetrievalHit hit = new RetrievalHit("src", 0.5d, "片段", mutable);

        mutable.put("page", "2");

        assertThat(hit.metadata())
                .as("元数据必须在构造时冻结")
                .containsEntry("page", "1");
    }

    /**
     * 检索模式是<b>枚举</b> —— 散落的字符串字面量会让装配期筛选拼错。
     */
    @Test
    @DisplayName("检索模式以枚举收敛取值")
    void retrievalModeIsAnEnum() {
        assertThat(RetrievalMode.values())
                .as("检索模式必须收敛为枚举")
                .containsExactlyInAnyOrder(
                        RetrievalMode.VECTOR,
                        RetrievalMode.KEYWORD,
                        RetrievalMode.HYBRID,
                        RetrievalMode.FILTERED);
    }

    /**
     * 索引结果必须显式报告失败明细 —— 失败不能被吞掉。
     *
     * <p><b>为什么是硬要求</b>：
     * 批量摄取若只返回一个「成功 N 条」，失败的那几条就消失了 ——
     * 业务方无从知道「某条知识没进去」，
     * 而这个问题往往在很久以后才被发现。
     */
    @Test
    @DisplayName("索引结果显式报告失败明细")
    void indexingResultReportsFailures() {
        IndexingResult result = new IndexingResult(
                3, java.util.List.of(new IndexingResult.IndexingFailure("src-4", "嵌入服务超时")));

        assertThat(result.fullySucceeded())
                .as("有失败时不得声称全部成功")
                .isFalse();
        assertThat(result.failures())
                .as("失败明细必须可查")
                .hasSize(1);
        assertThat(result.failures().get(0).sourceId())
                .as("失败明细须带来源标识 —— 否则无从知道是哪几条失败")
                .isEqualTo("src-4");
    }

    /**
     * 索引失败明细拒绝空来源标识与空原因。
     */
    @Test
    @DisplayName("索引失败明细拒绝空字段")
    void indexingFailureRejectsInvalidFields() {
        assertThatThrownBy(() -> new IndexingResult.IndexingFailure(" ", "原因"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingResult.IndexingFailure("src", " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 成功条数不得为负。
     */
    @Test
    @DisplayName("索引结果的负成功条数被拒绝")
    void indexingResultRejectsNegativeCount() {
        assertThatThrownBy(() -> new IndexingResult(-1, java.util.List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 端口标识必须稳定且符合命名口径。
     */
    @Test
    @DisplayName("知识检索端口有稳定的端口标识")
    void knowledgeRetrieverPortHasAStablePortId() {
        assertThat(KnowledgeRetrieverPort.PORT_ID)
                .as("端口标识不可为空白")
                .isNotBlank();
        assertThat(KnowledgeRetrieverPort.PORT_ID)
                .as("端口标识须为小写点分命名")
                .matches("[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)+");
        assertThat(KnowledgeIndexerPort.PORT_ID)
                .as("端口标识须为小写点分命名")
                .matches("[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)+");
    }
}
