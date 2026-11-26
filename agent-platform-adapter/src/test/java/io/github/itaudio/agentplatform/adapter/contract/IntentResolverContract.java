package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.intent.IntentResolution;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import java.util.List;
import java.util.function.Supplier;

/**
 * 意图解析端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个意图解析实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code IntentResolverContractTest}）把各实现逐个喂进来执行。
 * 这样「同一端口的多个实现通过同一组契约测试」这条 spec 要求
 * 才是<b>结构性保证</b>而不是口头承诺 ——
 * 新增实现只需加进参数清单，就自动受全部断言约束。
 *
 * <p><b>为什么断言是静态方法而不是 {@code @Test} 方法</b>：
 * JUnit 5 的参数化运行器只对 {@code @ParameterizedTest} 生效，
 * 而同一组断言要对<b>每个</b>实现各跑一遍。
 * 把断言写成静态方法、由参数化运行器逐个调用，
 * 断言既只写一份，又天然按实现维度重复执行。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「规则表尚未加载时解析必须报错」这类断言只有在未加载状态下才成立。
 * 传入工厂让每条断言各自产出一个新实例。
 *
 * <p><b>为什么断言写在测试侧而不是生产侧</b>：
 * 契约断言若写在生产代码里，它就成了「实现自己给自己打分」；
 * 放在测试侧，实现无法绕过 —— 实现只有两个选择：通过断言，或者不通过。
 */
public final class IntentResolverContract {

    /** 契约断言使用的输入文本 —— 命中规则。 */
    public static final String MATCHING_UTTERANCE = "查询上个月的销售额";

    /** 契约断言使用的兜底输入 —— 不命中任何规则。 */
    public static final String FALLBACK_UTTERANCE = "随便说点什么";

    /** 契约断言使用的空白输入。 */
    public static final String BLANK_UTTERANCE = "   ";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private IntentResolverContract() {
    }

    /**
     * 执行全部意图解析契约断言。
     *
     * @param resolverFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<IntentResolverPort> resolverFactory) {
        assertThat(resolverFactory).as("实现工厂不能为空").isNotNull();
        blankUtteranceIsRejected(resolverFactory);
        loadingIsRequiredForNonDegradedImplementations(resolverFactory);
        matchingUtteranceYieldsTheDeclaredIntent(resolverFactory);
        unmatchedUtteranceFallsBack(resolverFactory);
        fallbackIsExplicitlyMarked(resolverFactory);
        confidenceStaysWithinBounds(resolverFactory);
        degradationStateIsDeclared(resolverFactory);
        slotExtractionCapabilityIsDeclared(resolverFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * <p><b>为什么这条断言放在套件里而不是某个实现专属的测试里</b>：
     * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
     * 且「降级必须显式可见」。
     * 若这条检查写死某个实现类名，后来新增的实现就不会被纳入 ——
     * 而「清单里是否真有降级实现」是<b>清单整体</b>的性质，
     * 只有同时掌握整个清单的运行器才能断言。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations)
                .as("实现清单不能为空 —— 否则降级实现的覆盖要求无从校验")
                .isNotEmpty();
        List<Implementation> degraded = implementations.stream()
                .filter(Implementation::declaresDegradation)
                .toList();
        List<Implementation> production = implementations.stream()
                .filter(implementation -> !implementation.declaresDegradation())
                .toList();

        assertThat(degraded)
                .as("实现清单中必须至少有一个降级实现 —— "
                        + "否则依赖不可用时平台将直接失败，降级机制形同虚设")
                .isNotEmpty();
        assertThat(production)
                .as("实现清单中必须至少有一个非降级实现 —— "
                        + "否则降级与非降级无从区分，能力声明失去判别力")
                .isNotEmpty();
    }

    /**
     * 空白输入必须在调用时被拒绝。
     *
     * @param resolverFactory 实现工厂
     */
    public static void blankUtteranceIsRejected(Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();

        assertThatThrownBy(() -> resolver.resolve(BLANK_UTTERANCE))
                .as("空白输入必须被拒绝 —— 空的utterance 没有可解析的内容")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 非降级实现必须先加载规则表才能解析。
     *
     * <p><b>为什么这条断言在套件里</b>：
     * 「先加载后解析」是<b>平台级的顺序约束</b>，
     * 不是某个实现的实现细节 ——
     * 任何规则驱动的实现都必须遵守。
     *
     * <p><b>为什么降级实现豁免这条</b>：
     * 降级实现没有规则表，其 {@code loadRules()} 是空操作 ——
     * 它的价值恰恰在于「什么都不依赖也能给出确定行为」。
     * 若连这条也约束它，降级实现就得先「加载」一份它根本没有的规则表，
     * 降级反而成了新的故障点。
     * 是否豁免由实现<b>如实声明</b>的降级标记决定 ——
     * 因此降级事实本身就是契约的一部分。
     *
     * @param resolverFactory 实现工厂
     */
    public static void loadingIsRequiredForNonDegradedImplementations(
            Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        if (resolver.capability()
                .attribute(IntentResolverPort.DEGRADED)
                .map(Boolean::parseBoolean)
                .orElse(false)) {
            // 降级实现 —— 无规则表可加载，豁免顺序约束。
            assertThatCode(() -> resolver.loadRules())
                    .as("降级实现的 loadRules() 必须是无害的空操作")
                    .doesNotThrowAnyException();
            return;
        }

        assertThatThrownBy(() -> resolver.resolve(MATCHING_UTTERANCE))
                .as("规则表未加载时解析必须被拒绝 —— "
                        + "否则「意图识别前必须先有规则表」这条顺序约束形同虚设")
                .isInstanceOf(IntentResolverPort.IntentResolverException.class);
    }

    /**
     * 命中的输入必须得出规则声明的意图。
     *
     * <p><b>为什么降级实现豁免这条</b>：
     * 降级实现没有规则表，它对任何输入都返回兜底结果 ——
     * 那正是降级的定义（不依赖任何知识来源也能给出确定行为）。
     * 若这条也约束它，降级实现就得先「拥有」一份它根本没有的规则表。
     *
     * <p><b>但降级实现仍受另一条约束</b>：兜底结果必须<b>被显式标记</b>，
     * 否则调用方会把兜底当成正常识别结果继续往下走 ——
     * 那条由 {@link #fallbackIsExplicitlyMarked} 覆盖。
     *
     * @param resolverFactory 实现工厂
     */
    public static void matchingUtteranceYieldsTheDeclaredIntent(
            Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        resolver.loadRules();

        IntentResolution resolution = resolver.resolve(MATCHING_UTTERANCE);

        assertThat(resolution)
                .as("命中的输入必须得出解析结果")
                .isNotNull();
        assertThat(resolution.intentId())
                .as("解析结果的意图标识不得为空白")
                .isNotBlank();
        if (isDegraded(resolver)) {
            // 降级实现恒走兜底 —— 它没有规则可匹配。
            assertThat(resolution.fallback())
                    .as("降级实现对任何输入都应返回兜底结果")
                    .isTrue();
            return;
        }
        assertThat(resolution.intentId())
                .as("命中的输入必须得出规则声明的意图")
                .isNotEqualTo(IntentResolverPort.Constants.FALLBACK_INTENT);
    }

    /**
     * 未命中的输入必须走兜底。
     *
     * @param resolverFactory 实现工厂
     */
    public static void unmatchedUtteranceFallsBack(
            Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        resolver.loadRules();

        IntentResolution resolution = resolver.resolve(FALLBACK_UTTERANCE);

        assertThat(resolution)
                .as("未命中的输入必须给出解析结果 —— 不得抛异常")
                .isNotNull();
        assertThat(resolution.intentId())
                .as("未命中的输入必须走兜底意图")
                .isEqualTo(IntentResolverPort.Constants.FALLBACK_INTENT);
    }

    /**
     * 兜底必须被显式标记。
     *
     * <p><b>为什么这条不可省略</b>：
     * 若兜底结果与正常结果无法区分，
     * 「意图识别失败」就会表现为「识别成了某个奇怪意图」——
     * 调用方会照着错误意图继续往下走。
     *
     * @param resolverFactory 实现工厂
     */
    public static void fallbackIsExplicitlyMarked(Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        resolver.loadRules();

        IntentResolution resolution = resolver.resolve(FALLBACK_UTTERANCE);

        assertThat(resolution.fallback())
                .as("兜底结果必须被显式标记 —— 否则识别失败会伪装成识别成功")
                .isTrue();
        assertThat(resolution.requiresClarification())
                .as("兜底结果必须需要澄清 —— 识别不出来就该问，而不是往下走")
                .isTrue();
    }

    /**
     * 置信度必须落在 {@code [0, 1]} 区间。
     *
     * @param resolverFactory 实现工厂
     */
    public static void confidenceStaysWithinBounds(
            Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        resolver.loadRules();

        double matchingConfidence = resolver.resolve(MATCHING_UTTERANCE).confidence();
        double fallbackConfidence = resolver.resolve(FALLBACK_UTTERANCE).confidence();

        assertThat(matchingConfidence)
                .as("置信度必须落在 [0, 1] 区间")
                .isBetween(0.0d, 1.0d);
        assertThat(fallbackConfidence)
                .as("置信度必须落在 [0, 1] 区间")
                .isBetween(0.0d, 1.0d);
        assertThat(fallbackConfidence)
                .as("兜底结果的置信度必须低于命中结果 —— "
                        + "否则「没识别出来」会被当成「很有把握」")
                .isLessThanOrEqualTo(matchingConfidence);
    }

    /**
     * 降级标记必须被声明。
     *
     * @param resolverFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        String degraded = resolver.capability().attribute(IntentResolverPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 槽位提取能力必须被声明。
     *
     * @param resolverFactory 实现工厂
     */
    public static void slotExtractionCapabilityIsDeclared(
            Supplier<IntentResolverPort> resolverFactory) {
        IntentResolverPort resolver = resolverFactory.get();
        String supportsSlots = resolver.capability()
                .attribute(IntentResolverPort.SUPPORTS_SLOT_EXTRACTION)
                .orElse(null);

        assertThat(supportsSlots)
                .as("槽位提取能力必须被声明 —— "
                        + "否则调用方分不清「没有槽位」是「真的不缺」还是「识别不出来」")
                .isNotNull();
        assertThat(supportsSlots)
                .as("槽位提取能力的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 判断本实现是否声明自己是降级实现。
     *
     * @param resolver 实现
     * @return 声明为降级实现返回 {@code true}
     */
    private static boolean isDegraded(IntentResolverPort resolver) {
        return resolver.capability()
                .attribute(IntentResolverPort.DEGRADED)
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name           实现名称；用于断言失败时定位
     * @param resolverFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<IntentResolverPort> resolverFactory) {

        /**
         * 读取本实现的降级标记。
         *
         * @return 降级标记取值；未声明时返回 {@code null}
         */
        public String degradationFlag() {
            return resolverFactory.get().capability()
                    .attribute(IntentResolverPort.DEGRADED)
                    .orElse(null);
        }

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(degradationFlag());
        }
    }
}
