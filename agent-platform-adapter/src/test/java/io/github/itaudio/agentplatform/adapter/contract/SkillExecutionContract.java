package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.orchestration.SkillArgumentBinding;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionResult;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 技能执行端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个技能执行实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code SkillExecutionContractTest}）把各实现逐个喂进来执行。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「参数缺失必须被报告出来」这类断言只有在干净状态下才成立。
 *
 * <p><b>为什么断言写在测试侧而不是生产侧</b>：
 * 契约断言若写在生产代码里，它就成了「实现自己给自己打分」；
 * 放在测试侧，实现无法绕过 —— 实现只有两个选择：通过断言，或者不通过。
 */
public final class SkillExecutionContract {

    /** 契约断言使用的技能复合标识。 */
    public static final String SKILL_ID = "contract-source:contract-skill";

    /** 契约断言使用的空白技能标识。 */
    public static final String BLANK_ID = "   ";

    /** 契约断言使用的超时。 */
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** 契约断言使用的必填参数名 —— 生产实现把它登记为技能必需参数。 */
    public static final String REQUIRED_ARGUMENT = "known-argument";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private SkillExecutionContract() {
    }

    /**
     * 执行全部技能执行契约断言。
     *
     * @param executorFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<SkillExecutionPort> executorFactory) {
        assertThat(executorFactory).as("实现工厂不能为空").isNotNull();
        blankSkillIdIsRejected(executorFactory);
        bindingReportsBoundAndMissingArguments(executorFactory);
        missingArgumentsPreventExecutionWithLocatableError(executorFactory);
        executionReturnsResultCarryingSkillId(executorFactory);
        degradationStateIsDeclared(executorFactory);
        sandboxCapabilityIsDeclared(executorFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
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
     * 空白技能标识必须被拒绝。
     *
     * @param executorFactory 实现工厂
     */
    public static void blankSkillIdIsRejected(Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();

        assertThatThrownBy(() -> executor.resolve(BLANK_ID))
                .as("空白技能标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> executor.bindArguments(BLANK_ID, Map.of()))
                .as("空白技能标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> executor.execute(null))
                .as("空执行请求必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 参数绑定必须分别报告「绑上了」与「缺什么」。
     *
     * <p><b>为什么这条不可省略</b>：
     * 调用方要据此向用户追问，
     * 而追问必须知道<b>缺的是哪几个</b> ——
     * 「参数不完整」这句话没法拿去追问。
     * 若绑定结果只有一个布尔，缺失参数名就永远传不到调用方手上。
     *
     * @param executorFactory 实现工厂
     */
    public static void bindingReportsBoundAndMissingArguments(
            Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();

        SkillArgumentBinding binding =
                executor.bindArguments(SKILL_ID, Map.of("known-argument", "value"));

        assertThat(binding)
                .as("参数绑定必须返回绑定结果")
                .isNotNull();
        assertThat(binding.skillCompositeId())
                .as("绑定结果必须回传技能标识")
                .isEqualTo(SKILL_ID);
        assertThat(binding.boundArguments())
                .as("绑定结果必须报告已绑定的参数名")
                .isNotNull();
        assertThat(binding.missingArguments())
                .as("绑定结果必须报告缺失的参数名 —— 否则追问无从下手")
                .isNotNull();
    }

    /**
     * 执行结果必须回传技能标识。
     *
     * @param executorFactory 实现工厂
     */
    public static void executionReturnsResultCarryingSkillId(
            Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();

        SkillExecutionResult result = executor.execute(
                new SkillExecutionRequest(SKILL_ID, Map.of(REQUIRED_ARGUMENT, "value"), TIMEOUT));

        assertThat(result)
                .as("执行必须返回执行结果")
                .isNotNull();
        assertThat(result.skillCompositeId())
                .as("执行结果必须回传技能标识 —— 否则调用方无法把结果对回技能")
                .isEqualTo(SKILL_ID);
    }

    /**
     * 参数缺失时执行必须被拒绝，且必须指出缺了哪些参数。
     *
     * <p><b>为什么降级实现豁免这条</b>：
     * 降级的意义是「让链路继续跑」——
     * 若降级实现因为缺参数而失败，它就比生产实现还严格，
     * 降级反而成了新的故障点。
     * 降级实现<b>如实报告</b>绑上了哪些参数，但不因此拒绝执行。
     *
     * <p><b>为什么生产实现必须指出缺了什么</b>：
     * 「技能执行失败」这句话没法拿去追问用户；
     * 只有「缺少参数 X、Y」才能驱动下一轮交互。
     *
     * @param executorFactory 实现工厂
     */
    public static void missingArgumentsPreventExecutionWithLocatableError(
            Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();

        if (isDegraded(executor)) {
            // 降级实现不因缺参数而失败 —— 它只如实报告，不拒绝执行。
            assertThat(executor.execute(new SkillExecutionRequest(
                            SKILL_ID, Map.of(), TIMEOUT)))
                    .as("降级实现不得因参数缺失而失败 —— 降级是为了让链路继续跑")
                    .isNotNull();
            return;
        }

        assertThatThrownBy(() -> executor.execute(
                        new SkillExecutionRequest(SKILL_ID, Map.of(), TIMEOUT)))
                .as("参数缺失时执行必须被拒绝 —— 否则技能会带着残缺输入跑完")
                .isInstanceOf(SkillExecutionPort.SkillExecutionException.class)
                .hasMessageContaining("known-argument");
    }

    /**
     * 判断本实现是否声明自己是降级实现。
     *
     * @param executor 实现
     * @return 声明为降级实现返回 {@code true}
     */
    private static boolean isDegraded(SkillExecutionPort executor) {
        return executor.capability()
                .attribute(SkillExecutionPort.DEGRADED)
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    /**
     * 降级标记必须被声明。
     *
     * @param executorFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();
        String degraded = executor.capability().attribute(SkillExecutionPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 沙箱能力必须被声明。
     *
     * @param executorFactory 实现工厂
     */
    public static void sandboxCapabilityIsDeclared(Supplier<SkillExecutionPort> executorFactory) {
        SkillExecutionPort executor = executorFactory.get();
        String supportsSandbox = executor.capability()
                .attribute(SkillExecutionPort.SUPPORTS_SANDBOX)
                .orElse(null);

        assertThat(supportsSandbox)
                .as("沙箱能力必须被声明 —— 谎称支持会让调用方以为技能在隔离环境里跑")
                .isNotNull();
        assertThat(supportsSandbox)
                .as("沙箱能力的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 构造一条契约测试用的技能描述。
     *
     * @param compositeId 技能复合标识
     * @return 技能描述
     */
    public static SkillDescriptor skillDescriptor(String compositeId) {
        int separator = compositeId.indexOf(':');
        String source = separator < 0 ? "contract-source" : compositeId.substring(0, separator);
        String skillId = separator < 0 ? compositeId : compositeId.substring(separator + 1);
        return new SkillDescriptor(
                skillId,
                skillId,
                "契约测试技能描述",
                "契约测试技能正文",
                source);
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name            实现名称；用于断言失败时定位
     * @param executorFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<SkillExecutionPort> executorFactory) {

        /**
         * 读取本实现的降级标记。
         *
         * @return 降级标记取值；未声明时返回 {@code null}
         */
        public String degradationFlag() {
            return executorFactory.get().capability()
                    .attribute(SkillExecutionPort.DEGRADED)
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
