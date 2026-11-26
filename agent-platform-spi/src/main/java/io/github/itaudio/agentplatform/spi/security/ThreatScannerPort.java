package io.github.itaudio.agentplatform.spi.security;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 威胁扫描端口 —— 第 15 层（安全体系）的可插拔边界。
 *
 * <p><b>fail-close 是本契约最重要的语义</b>：
 * 当扫描器本身不可用（实现抛异常、返回空结果、策略缺失）时，
 * 平台 SHALL <b>拒绝</b>请求，而不是放行。
 *
 * <p><b>为什么必须是 fail-close 而不是 fail-open</b>：
 * 安全组件的不可用是<b>状态未知</b>，不是「状态安全」。
 * fail-open 把「不知道有没有风险」当成了「没有风险」——
 * 而扫描器恰恰最容易在压力最大时被拖垮（那时也正是最需要它的时候）。
 * fail-open 的代价是不对称的：漏放行的代价是安全事故，
 * 误拒绝的代价是可用性损失 ——
 * 后者可以人工介入，前者不能。
 *
 * <p><b>契约层强制而非依赖实现自觉</b>：
 * 本契约用<b>结果类型</b>把「拒绝」做成显式的一等取值，
 * 而<b>不</b>把「放行」做成「没抛异常即放行」——
 * 后者让实现只要不抛异常就能放行，与 fail-close 完全相反。
 * 实现要放行，必须<b>显式</b>给出一个放行结论。
 *
 * <p><b>输入扫描与输出审核是同一契约的两个方向</b>：
 * 二者的判定逻辑一致（都是「按策略判断一段文本是否可放行」），
 * 拆成两个端口会让「同一套策略在两个方向上口径不一」成为可能。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface ThreatScannerPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "security.threat";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 扫描输入。
     *
     * @param content 待扫描的输入内容；不可为 {@code null}
     * @return 扫描结论；不可为 {@code null}
     * @throws IllegalArgumentException 内容为 {@code null} 时抛出
     */
    ScanOutcome scanInput(String content);

    /**
     * 审核输出。
     *
     * @param content 待审核的输出内容；不可为 {@code null}
     * @return 扫描结论；不可为 {@code null}
     * @throws IllegalArgumentException 内容为 {@code null} 时抛出
     */
    ScanOutcome scanOutput(String content);

    /**
     * 返回本实现当前生效的策略来源标识。
     *
     * <p><b>为什么策略来源必须可查</b>：
     * 扫描结论只说「不允许」，却不说「依据哪条策略不允许」时，
     * 误拦截无法定位、策略漂移无法发现。
     *
     * @return 策略来源标识；不可为空白
     */
    String policySource();

    /**
     * 返回当前生效的策略规则标识列表。
     *
     * @return 策略规则标识列表；不可为 {@code null}
     */
    List<String> activePolicies();

    /**
     * 扫描结论 —— 放行或拒绝，以及拒绝的理由。
     *
     * <p><b>放行必须显式</b>：本契约没有「默认放行」这种状态。
     * 实现要放行，只能显式构造 {@link #allow()}；
     * 要拒绝，只能显式构造 {@link #deny(String, String)}。
     * 扫描器故障时，正确做法是<b>构造一个拒绝结论</b>，
     * 而不是抛异常让调用方自行猜测该怎么处理 ——
     * 猜测的结果通常是不放行，但也有例外，而那个例外就是事故。
     *
     * @param allowed   是否放行
     * @param reason    判定理由；放行时为固定说明文本，拒绝时为具体原因
     * @param policyId  命中的策略规则标识；放行时为空
     * @param degraded  本次结论是否因扫描器不可用而得出（fail-close 触发）
     */
    record ScanOutcome(boolean allowed, String reason, String policyId, boolean degraded) {

        /**
         * 放行结论的固定理由文本。
         *
         * <p><b>为什么放行也要有理由</b>：
         * 「没有理由」与「有理由说通过」在审计上是两件事。
         * 固定文本让「放行过」这件事在审计记录里同样留痕。
         */
        public static final String ALLOW_REASON = "未命中任何风险策略";

        /**
         * 构造放行结论。
         *
         * @return 放行结论
         */
        public static ScanOutcome allow() {
            return new ScanOutcome(true, ALLOW_REASON, null, false);
        }

        /**
         * 构造放行结论并显式标注来源策略。
         *
         * @param policyId 命中的策略规则标识；不可为空白
         * @return 放行结论
         * @throws IllegalArgumentException 策略标识为空白时抛出
         */
        public static ScanOutcome allow(String policyId) {
            if (policyId == null || policyId.isBlank()) {
                throw new IllegalArgumentException("策略规则标识不能为空");
            }
            return new ScanOutcome(true, ALLOW_REASON, policyId.trim(), false);
        }

        /**
         * 构造拒绝结论。
         *
         * @param reason  拒绝原因；不可为空白
         * @param policyId 命中的策略规则标识；不可为空白
         * @return 拒绝结论
         * @throws IllegalArgumentException 原因为空白或策略标识为空白时抛出
         */
        public static ScanOutcome deny(String reason, String policyId) {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("拒绝原因不能为空");
            }
            if (policyId == null || policyId.isBlank()) {
                throw new IllegalArgumentException("策略规则标识不能为空");
            }
            return new ScanOutcome(false, reason.trim(), policyId.trim(), false);
        }

        /**
         * 构造因扫描器不可用而产生的拒绝结论（fail-close）。
         *
         * <p><b>这是 fail-close 的标准出口</b>：
         * 扫描器不可用时必须走这个构造，
         * 它把「因故障而拒绝」与「因命中策略而拒绝」区分开 ——
         * 两者对运维的处置方式完全不同
         * （前者要去修扫描器，后者要调策略）。
         *
         * @param reason 故障原因；不可为空白
         * @return 拒绝结论
         * @throws IllegalArgumentException 原因为空白时抛出
         */
        public static ScanOutcome denyDueToFailure(String reason) {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("扫描器不可用的原因不能为空");
            }
            return new ScanOutcome(false, "扫描器不可用，已按 fail-close 拒绝: " + reason.trim(),
                    "fail-close", true);
        }

        /**
         * 规范化构造：校验理由非空。
         *
         * @throws IllegalArgumentException 理由为空白时抛出
         */
        public ScanOutcome {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("扫描结论的理由不能为空");
            }
            reason = reason.trim();
        }
    }
}
