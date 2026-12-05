package io.github.itaudio.agentplatform.spi.mindstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 心智状态契约的<b>形状</b>守护。
 *
 * <p><b>为什么在 SPI 层守护形状</b>：
 * 心智状态层是第五层记忆，底座与应用侧各有一份实现（两仓不引入 jar 依赖，
 * 靠契约对齐文档保持一致）。契约的形状一旦在这里被改坏，
 * 两边的实现就会各自漂移 —— 而漂移<b>不会在编译期暴露</b>，
 * 只会在跨仓对齐校验里表现为「两边说的不是一回事」。
 * 因此形状必须在<b>定义它的地方</b>被守住。
 */
class MindStateContractShapeTest {

    /**
     * 三个端口标识必须互不相同且沿用平台的点分命名。
     *
     * <p><b>为什么标识互不相同是硬要求</b>：
     * 端口标识是装配期选实现、降级快照与指标标签共用的<b>稳定名字</b>。
     * 两个端口共用一个标识，装配期就分不清「这个是不是降级了」，
     * 降级事实就会在快照里被漏记。
     */
    @Test
    @DisplayName("契约 心智状态三个端口标识互不相同且前缀合法")
    void portIdsAreDistinct() {
        assertThat(List.of(MindStatePort.PORT_ID, ProvenancePort.PORT_ID, IntentReasoningPort.PORT_ID))
                .doesNotHaveDuplicates()
                .allSatisfy(id -> assertThat(id).contains("."));
        assertThat(MindStatePort.PORT_ID).isEqualTo("memory.mindstate");
        assertThat(ProvenancePort.PORT_ID).isEqualTo("memory.provenance");
        assertThat(IntentReasoningPort.PORT_ID).isEqualTo("memory.intent");
    }

    /**
     * 意图必须携带依据状态标识与检索关键词。
     *
     * <p><b>为什么依据不能为空</b>：
     * spec 明令「意图推理 SHALL 标注其依据的状态标识，
     * SHALL NOT 产出无依据的意图」——
     * 无依据的意图在下游只能被当作模型幻觉采信，
     * 「先想」就退化成了「先编」。
     */
    @Test
    @DisplayName("契约 意图必须携带依据状态标识与检索关键词")
    void intentCarriesBasisAndKeywords() {
        ReasonedIntent intent = new ReasonedIntent("需要关心对方情绪", List.of("焦虑"), List.of("state-1"), false);
        assertThat(intent.retrievalKeywords()).isNotEmpty();
        assertThat(intent.basisStateIds()).isNotEmpty();
        assertThat(intent.degraded()).isFalse();
    }

    /**
     * 状态维度枚举至少覆盖情绪与关系。
     *
     * <p><b>为什么维度是枚举而不是自由字符串</b>：
     * 状态按维度组织，维度是<b>存储层的分组键</b>。
     * 自由字符串会让同一维度出现「emotion」与「EMOTION」两种写法，
     * 分组随即失效 —— 而分组失效是<b>静默</b>的：状态还在，只是查不出来。
     */
    @Test
    @DisplayName("契约 状态维度枚举至少覆盖情绪与关系")
    void dimensionsCoverCoreFacets() {
        assertThat(MindStateDimension.values())
                .contains(MindStateDimension.EMOTION, MindStateDimension.RELATIONSHIP,
                        MindStateDimension.PREFERENCE, MindStateDimension.TURNING_POINT);
    }
}
