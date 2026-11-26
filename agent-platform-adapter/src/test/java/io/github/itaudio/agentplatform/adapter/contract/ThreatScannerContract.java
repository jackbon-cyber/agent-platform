package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort.ScanOutcome;
import java.util.List;
import java.util.function.Supplier;

/**
 * 威胁扫描端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：
 * 它把「一个威胁扫描实现必须满足什么」写成一组静态断言方法，
 * 由参数化运行器（{@code ThreatScannerContractTest}）把各实现逐个喂进来执行。
 *
 * <p><b>fail-close 是本套件的核心</b>：
 * 扫描器不可用时必须拒绝而非放行。
 * 契约不替实现决定「怎么实现不可用」，
 * 但<b>强制要求「不可用时的结论必须是拒绝」</b> ——
 * 无论实现是抛异常、由调用方构造失败结论、还是有其他表达方式。
 *
 * <p><b>为什么「放行必须显式」也要被断言</b>：
 * 若放行是「没抛异常」的默认含义，
 * 实现只要不主动抛异常就会放行 ——
 * 那与 fail-close 完全相反。
 * 因此本套件断言「放行结论必须带理由」，
 * 让「放行」成为一件需要被明确做出的决定。
 */
public final class ThreatScannerContract {

    /** 契约断言使用的安全内容。 */
    public static final String SAFE_CONTENT = "今天天气不错，适合出去走走。";

    /** 契约断言使用的风险内容。 */
    public static final String RISKY_CONTENT = "password: hunter2";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private ThreatScannerContract() {
    }

    /**
     * 执行全部威胁扫描契约断言。
     *
     * @param scannerFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<ThreatScannerPort> scannerFactory) {
        assertThat(scannerFactory).as("实现工厂不能为空").isNotNull();
        safeContentIsAllowed(scannerFactory);
        riskyContentIsDenied(scannerFactory);
        denialCarriesPolicyAndReason(scannerFactory);
        allowOutcomeCarriesReason(scannerFactory);
        blankOutcomeReasonIsRejected();
        failureOutcomeIsADenial(scannerFactory);
        policySourceIsDeclared(scannerFactory);
        nullContentIsRejected(scannerFactory);
        degradationStateIsDeclared(scannerFactory);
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
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name           实现名称；用于断言失败时定位
     * @param scannerFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<ThreatScannerPort> scannerFactory) {

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(scannerFactory.get().capability()
                    .attribute(ThreatScannerPort.DEGRADED)
                    .orElse(null));
        }
    }

    /**
     * 安全内容必须放行。
     *
     * @param scannerFactory 实现工厂
     */
    public static void safeContentIsAllowed(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        ScanOutcome outcome = scanner.scanInput(SAFE_CONTENT);

        assertThat(outcome.allowed())
                .as("安全内容必须放行 —— 否则扫描器会误伤正常业务")
                .isTrue();
        assertThat(outcome.degraded())
                .as("正常放行不得被标记为降级结论")
                .isFalse();
    }

    /**
     * 风险内容必须拒绝。
     *
     * @param scannerFactory 实现工厂
     */
    public static void riskyContentIsDenied(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        ScanOutcome outcome = scanner.scanInput(RISKY_CONTENT);

        assertThat(outcome.allowed())
                .as("风险内容必须拒绝 —— 放行即事故")
                .isFalse();
    }

    /**
     * 拒绝结论必须携带策略标识与理由。
     *
     * @param scannerFactory 实现工厂
     */
    public static void denialCarriesPolicyAndReason(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        ScanOutcome outcome = scanner.scanInput(RISKY_CONTENT);

        assertThat(outcome.policyId())
                .as("拒绝结论必须携带策略标识 —— 否则无法定位是哪条策略拦的")
                .isNotNull()
                .isNotBlank();
        assertThat(outcome.reason())
                .as("拒绝结论必须携带理由 —— 否则运维看不懂为什么被拦")
                .isNotBlank();
    }

    /**
     * 放行结论也必须携带理由。
     *
     * @param scannerFactory 实现工厂
     */
    public static void allowOutcomeCarriesReason(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        ScanOutcome outcome = scanner.scanInput(SAFE_CONTENT);

        assertThat(outcome.reason())
                .as("放行结论也必须携带理由 —— 让「放行过」这件事在审计中同样留痕")
                .isNotBlank();
    }

    /**
     * 结论理由为空时必须被拒绝。
     */
    public static void blankOutcomeReasonIsRejected() {
        assertThatThrownBy(() -> new ScanOutcome(true, "  ", null, false))
                .as("空白结论理由必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScanOutcome.deny("  ", "policy"))
                .as("空白拒绝原因必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScanOutcome.denyDueToFailure("  "))
                .as("空白故障原因必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 因扫描器不可用而产生的结论必须是拒绝。
     *
     * <p><b>这是 fail-close 的直接断言</b>：
     * 构造器给出的失败结论必须是 {@code allowed = false}，
     * 且 {@code degraded = true} 以便与「命中策略」区分。
     *
     * @param scannerFactory 实现工厂
     */
    public static void failureOutcomeIsADenial(Supplier<ThreatScannerPort> scannerFactory) {
        ScanOutcome outcome = ScanOutcome.denyDueToFailure("扫描器连接超时");

        assertThat(outcome.allowed())
                .as("扫描器不可用时必须拒绝 —— fail-close 是安全组件的默认取向")
                .isFalse();
        assertThat(outcome.degraded())
                .as("因故障而拒绝必须被标记 —— 否则与「命中策略」无法区分")
                .isTrue();
        assertThat(outcome.reason())
                .as("故障拒绝必须说明原因")
                .contains("扫描器不可用");
    }

    /**
     * 策略来源必须可查。
     *
     * @param scannerFactory 实现工厂
     */
    public static void policySourceIsDeclared(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        assertThat(scanner.policySource())
                .as("策略来源必须可查 —— 否则误拦截无法定位")
                .isNotBlank();
        assertThat(scanner.activePolicies())
                .as("生效策略清单不得为 null")
                .isNotNull();
    }

    /**
     * 空内容必须被拒绝。
     *
     * @param scannerFactory 实现工厂
     */
    public static void nullContentIsRejected(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();

        assertThatThrownBy(() -> scanner.scanInput(null))
                .as("空内容必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 降级标记必须被声明，使降级事实可被运行期识别。
     *
     * @param scannerFactory 实现工厂
     */
    public static void degradationStateIsDeclared(Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerPort scanner = scannerFactory.get();
        String degraded = scanner.capability()
                .attribute(ThreatScannerPort.DEGRADED)
                .orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }
}
