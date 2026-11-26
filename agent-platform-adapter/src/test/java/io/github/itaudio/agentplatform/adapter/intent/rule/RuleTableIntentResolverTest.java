package io.github.itaudio.agentplatform.adapter.intent.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.intent.IntentResolution;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 规则表意图解析器的实现专属测试 —— 覆盖契约套件管不到的语义。
 *
 * <p><b>为什么这些断言不在契约套件里</b>：
 * 契约套件约束的是「任何实现都必须满足」的<b>通用</b>语义；
 * 而「规则表怎么匹配、槽位怎么提取、置信度怎么算」
 * 是<b>这一种实现特有</b>的语义 ——
 * 把它写进套件，就等于把契约套件绑死在某一种实现上，
 * 新增另一种规则实现时反而要改套件。
 */
class RuleTableIntentResolverTest {

    /** 契约测试使用的规则条目。 */
    private static final List<IntentResolverPort.Constants.Rule> RULES = List.of(
            new IntentResolverPort.Constants.Rule(
                    "sales.query",
                    List.of("查询{period}的销售额"),
                    List.of("period")),
            new IntentResolverPort.Constants.Rule(
                    "greeting",
                    List.of("你好", "hello"),
                    List.of()));

    /**
     * 产出一条已加载规则表的解析器。
     *
     * @return 解析器
     */
    private static RuleTableIntentResolver loadedResolver() {
        RuleTableIntentResolver resolver = new RuleTableIntentResolver(RULES);
        resolver.loadRules();
        return resolver;
    }

    @Test
    @DisplayName("槽位从模式的具名占位符中提取")
    void slotsAreExtractedFromNamedPlaceholders() {
        IntentResolution resolution = loadedResolver().resolve("查询上个月的销售额");

        assertThat(resolution.intentId()).isEqualTo("sales.query");
        assertThat(resolution.slots())
                .as("占位符 {period} 捕获到的文本必须进入槽位")
                .containsEntry("period", "上个月");
        assertThat(resolution.missingSlots())
                .as("已捕获的槽位不得同时列为缺失")
                .isEmpty();
        assertThat(resolution.fallback()).isFalse();
    }

    @Test
    @DisplayName("缺失的必填槽位必须被如实报告")
    void missingRequiredSlotsAreReported() {
        IntentResolution resolution = loadedResolver().resolve("查询的销售额");

        assertThat(resolution.intentId()).isEqualTo("sales.query");
        assertThat(resolution.missingSlots())
                .as("捕获不到值的必填槽位必须列入缺失清单")
                .containsExactly("period");
        assertThat(resolution.requiresClarification())
                .as("有缺失槽位时必须需要澄清")
                .isTrue();
    }

    @Test
    @DisplayName("命中靠后的模式时置信度低于命中第一条模式")
    void laterPatternsYieldLowerConfidence() {
        RuleTableIntentResolver resolver = new RuleTableIntentResolver(List.of(
                new IntentResolverPort.Constants.Rule(
                        "greeting",
                        List.of("你好", "hello"),
                        List.of())));
        resolver.loadRules();

        double primaryConfidence = resolver.resolve("你好").confidence();
        double secondaryConfidence = resolver.resolve("hello").confidence();

        assertThat(primaryConfidence)
                .as("命中第一条模式应给满置信度")
                .isEqualTo(RuleTableIntentResolver.PRIMARY_PATTERN_CONFIDENCE);
        assertThat(secondaryConfidence)
                .as("命中靠后的模式应给更低置信度 —— 否则「要不要追问」失去依据")
                .isLessThan(primaryConfidence);
    }

    @Test
    @DisplayName("规则表为空时加载必须失败")
    void loadingAnEmptyRuleTableFails() {
        RuleTableIntentResolver resolver = new RuleTableIntentResolver(List.of());

        assertThatThrownBy(resolver::loadRules)
                .as("空规则表必须让加载失败 —— 否则「有规则」是假象")
                .isInstanceOf(IntentResolverPort.IntentResolverException.class);
    }

    @Test
    @DisplayName("未加载规则表时解析必须失败")
    void resolvingBeforeLoadingFails() {
        RuleTableIntentResolver resolver = new RuleTableIntentResolver(RULES);

        assertThatThrownBy(() -> resolver.resolve("你好"))
                .as("未加载规则表时解析必须失败")
                .isInstanceOf(IntentResolverPort.IntentResolverException.class);
    }
}
