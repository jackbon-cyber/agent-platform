package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.spi.skill.SkillCandidate;
import io.github.itaudio.agentplatform.spi.skill.SkillScanResult;
import io.github.itaudio.agentplatform.spi.skill.SkillScanner;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;

/**
 * 威胁扫描端口 → 技能安全扫描器的<b>契约桥接</b>。
 *
 * <p><b>为什么需要桥接</b>：
 * {@link ThreatScannerPort} 是<b>通用威胁扫描</b>契约
 * （扫输入、扫输出、给出策略来源），
 * {@link SkillScanner} 是<b>技能准入</b>契约（扫一个候选技能，给出通过与否）。
 * 二者<b>不是</b>同一抽象的两种叫法：
 * 前者面向任意文本的策略判定，后者面向技能晋升的准入结论。
 * 但能力侧（{@code SkillCapability}）消费的是后者，
 * 端口侧解析出的是前者 —— 中间这道缝必须有人接上，
 * 否则「部署配置选了 threat 扫描服务，技能晋升却仍走平台内置扫描器」，
 * 配置写了也不生效。
 *
 * <p><b>桥接的语义取舍</b>：
 * <ul>
 *   <li><b>扫描内容</b> —— 用候选技能的<b>正文</b>发起输入扫描。
 *       技能正文是待准入的主要内容，扫描它才是威胁扫描端口的用武之地。</li>
 *   <li><b>结论映射</b> —— 端口放行 → 技能扫描通过；
 *       端口拒绝 → 技能扫描未通过，并<b>原样带上端口给出的理由与策略标识</b>，
 *       使「为什么被拦」在技能审计记录里仍然可定位。</li>
 *   <li><b>fail-close</b> —— 端口扫描器自身故障时，
 *       桥接<b>构造拒绝结论</b>而不是抛异常 ——
 *       与端口契约「fail-close」的要求一致；
 *       放行一个没扫过的技能等于没扫描。</li>
 * </ul>
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class ThreatPortSkillScanner implements SkillScanner {

    /** 桥接扫描器标识前缀 —— 用于在能力侧标识「这个扫描器来自端口」。 */
    public static final String BRIDGED_SCANNER_ID_PREFIX = "port:";

    /** 被桥接的威胁扫描端口实现。 */
    private final ThreatScannerPort delegate;

    /**
     * 以端口实现构造桥接扫描器。
     *
     * @param delegate 端口实现；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public ThreatPortSkillScanner(ThreatScannerPort delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("被桥接的威胁扫描端口实现不能为空");
        }
        this.delegate = delegate;
    }

    @Override
    public String id() {
        return delegate.id();
    }

    @Override
    public boolean available() {
        // 端口实现的可用性由装配期的端口解析负责（供给失败即降级），
        // 桥接不重复判定 —— 重复判定会让「装配期判定可用、运行期判定不可用」
        // 这种自相矛盾的状态出现。
        return true;
    }

    @Override
    public SkillScanResult scan(SkillCandidate candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("候选技能不能为空");
        }
        String content = candidate.descriptor() == null
                ? ""
                : candidate.descriptor().content();
        ThreatScannerPort.ScanOutcome outcome;
        try {
            outcome = delegate.scanInput(content);
        } catch (RuntimeException failure) {
            // fail-close：扫描器故障时构造拒绝结论，不放行。
            // 抛异常让调用方自行猜测该怎么处理，猜测的结果通常是不放行，
            // 但也有例外 —— 而那个例外就是事故。
            return SkillScanResult.failed(
                    "威胁扫描端口 " + delegate.id() + " 扫描失败，按 fail-close 拒绝: "
                            + failure.getMessage(),
                    delegate.id());
        }
        if (outcome == null) {
            return SkillScanResult.failed(
                    "威胁扫描端口 " + delegate.id() + " 返回了空的扫描结论，按 fail-close 拒绝",
                    delegate.id());
        }
        if (outcome.allowed()) {
            return SkillScanResult.passed(
                    outcome.reason() == null || outcome.reason().isBlank()
                            ? "威胁扫描端口 " + delegate.id() + " 未命中风险策略"
                            : outcome.reason(),
                    delegate.id());
        }
        // 拒绝时把策略标识带上 —— 误拦截需要定位到具体策略。
        String conclusion = outcome.policyId() == null || outcome.policyId().isBlank()
                ? outcome.reason()
                : outcome.reason() + "（命中策略 " + outcome.policyId() + "）";
        return SkillScanResult.failed(conclusion, delegate.id());
    }
}
