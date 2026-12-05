package io.github.itaudio.agentplatform.spi.mindstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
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

    /**
     * 心智状态记录拒绝非法输入。
     *
     * <p><b>为什么这些必须是构造期的硬失败</b>：
     * 空白标识会让状态无法被回查，越界或 {@code NaN} 置信度会被后续的
     * 「取最高置信度」排序<b>放大</b>成错误的判断 ——
     * 而它们都来自一次手滑或一次模型输出的越界值，
     * 不该由下游去猜这条记录是不是坏的。
     */
    @Test
    @DisplayName("契约 心智状态记录拒绝非法输入")
    void mindStateRecordRejectsInvalidInput() {
        assertThatThrownBy(() -> new MindStateRecord("  ", "t", "o", "emotion", "v", 0.5d, Instant.now(), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", "v", 1.5d, Instant.now(), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", "v", Double.NaN, Instant.now(), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 维度与取值同样不可为空白 —— 它们是状态的分组键与内容。
     */
    @Test
    @DisplayName("契约 心智状态记录拒绝空白维度与空白取值")
    void mindStateRecordRejectsBlankDimensionAndValue() {
        assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", " ", "v", 0.5d, Instant.now(), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", " ", 0.5d, Instant.now(), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 发生时间不可缺失 —— 它是时间截断与倒序排序的依据。
     */
    @Test
    @DisplayName("契约 心智状态记录拒绝缺失的发生时间")
    void mindStateRecordRejectsMissingCreatedAt() {
        assertThatThrownBy(() -> new MindStateRecord("id", "t", "o", "emotion", "v", 0.5d, null, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 作用域缺失时回落到缺省值，而不是让整批提炼失败。
     *
     * <p><b>为什么回落而不是拒绝</b>：
     * 让「这条状态落在了缺省作用域」成为一件<b>可审计的事实</b>，
     * 好过一条需要下游猜测的空洞记录。
     */
    @Test
    @DisplayName("契约 心智状态记录的作用域缺失时回落到缺省值")
    void mindStateRecordFallsBackToDefaultScope() {
        MindStateRecord record = new MindStateRecord("id", " ", " ", "emotion", "v", 0.5d, Instant.now(), false);
        assertThat(record.tenantId()).isEqualTo(MindStateRecord.DEFAULT_TENANT_ID);
        assertThat(record.ownerKey()).isEqualTo(MindStateRecord.DEFAULT_OWNER_KEY);
    }

    /**
     * 无依据的意图不可表示。
     *
     * <p><b>为什么空依据必须是失败而不是「弱意图」</b>：
     * spec 明令「SHALL NOT 产出无依据的意图」——
     * 允许空依据，这条 SHALL 就只是一句文档，
     * 实现漏标依据时契约层既不拦、测试也无从断言。
     */
    @Test
    @DisplayName("契约 无依据的意图不可表示 —— 空依据被拒")
    void intentWithoutBasisIsRejected() {
        assertThatThrownBy(() -> new ReasonedIntent("意图", List.of("词"), List.of(), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 依据全是空白项与依据为空是一回事 —— 过滤之后同样不得为空。
     */
    @Test
    @DisplayName("契约 依据全为空白项时同样被拒 —— 过滤之后依据不得为空")
    void intentWithBlankOnlyBasisIsRejected() {
        assertThatThrownBy(() -> new ReasonedIntent("意图", List.of("词"), List.of(" ", "  "), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 空白关键词项被剔除，但依据项必须保留 —— 依据不可丢。
     */
    @Test
    @DisplayName("契约 意图剔除空白关键词项但保留有效依据")
    void intentDropsBlankKeywordsButKeepsBasis() {
        ReasonedIntent intent = new ReasonedIntent("意图", java.util.Arrays.asList("词", " ", null), List.of("state-1"), false);
        assertThat(intent.retrievalKeywords()).containsExactly("词");
        assertThat(intent.basisStateIds()).containsExactly("state-1");
    }

    /**
     * 能力键名必须是端口接口上的平台级常量，不得另立一套词汇表。
     *
     * <p><b>为什么这条要守住</b>：
     * 能力键名是跨模块的公共标识，装配期拿「要求」比对「声明」，
     * 两边必须用同一份拼写才能比对成功。
     * 各端口自带一份字面量，键名迟早漂移，
     * 而漂移的表现是「装配期以为不支持，实际支持」或反过来。
     */
    @Test
    @DisplayName("契约 能力键名声明在端口接口上且降级键指向平台级常量")
    void capabilityKeysLiveOnThePortInterfaces() {
        assertThat(MindStatePort.SUPPORTED_DIMENSION_COUNT).isEqualTo("supportedDimensionCount");
        assertThat(MindStatePort.SUPPORTS_CONFIDENCE_UPDATE).isEqualTo("supportsConfidenceUpdate");
        assertThat(MindStatePort.SUPPORTS_EVIDENCE_RECOMPUTATION).isEqualTo("supportsEvidenceRecomputation");
        assertThat(IntentReasoningPort.PRODUCES_STRUCTURED_INTENT).isEqualTo("producesStructuredIntent");
        assertThat(IntentReasoningPort.SUPPORTS_BASIS_ANNOTATION).isEqualTo("supportsBasisAnnotation");
        assertThat(IntentReasoningPort.REASONING_COST_LEVEL).isEqualTo("reasoningCostLevel");
        assertThat(MindStatePort.DEGRADED)
                .isEqualTo(io.github.itaudio.agentplatform.spi.port.PortCapability.DEGRADED);
        assertThat(IntentReasoningPort.DEGRADED)
                .isEqualTo(io.github.itaudio.agentplatform.spi.port.PortCapability.DEGRADED);
    }

    /**
     * 维度标签的解析失败必须显式暴露，不静默回落。
     *
     * <p><b>为什么未知标签要抛异常</b>：
     * 静默回落会把一条状态放进错误的分组，
     * 而分组失效是<b>静默</b>的：状态还在，只是查不出来。
     */
    @Test
    @DisplayName("契约 未知维度标签被显式拒绝 —— 不静默回落")
    void unknownDimensionLabelIsRejected() {
        assertThat(MindStateDimension.fromLabel("emotion")).isEqualTo(MindStateDimension.EMOTION);
        assertThatThrownBy(() -> MindStateDimension.fromLabel("EMOTION"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MindStateDimension.fromLabel(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
