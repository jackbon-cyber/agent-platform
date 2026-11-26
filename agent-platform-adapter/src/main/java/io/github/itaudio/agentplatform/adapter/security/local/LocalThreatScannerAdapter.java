package io.github.itaudio.agentplatform.adapter.security.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 本地规则威胁扫描器 —— 威胁扫描端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 外部审计服务不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 没有外部安全服务时，用本地规则做兜底扫描。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>fail-close 在本类有三条具体出口</b>：
 * <ol>
 *   <li>策略集合为空 → 全部拒绝（策略缺失是「不知道有没有风险」）；</li>
 *   <li>扫描过程中规则求值抛异常 → 拒绝（不是放行）；</li>
 *   <li>扫描器本身不可用 → 由调用方构造
 *       {@link ScanOutcome#denyDueToFailure(String)}。</li>
 * </ol>
 * 三条出口都指向<b>拒绝</b>，没有一条指向放行 ——
 * 这正是 fail-close 的全部含义。
 *
 * <p><b>规则表用「模式 + 策略标识 + 说明」三段结构</b>：
 * 说明必须存在 ——
 * 误拦截时运维要能看懂「为什么被拦」，
 * 只有模式没有说明的规则表等于没有规则表。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalThreatScannerAdapter implements ThreatScannerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.SECURITY_THREAT_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = ThreatScannerPort.PORT_ID;

    /** 策略来源标识。 */
    public static final String POLICY_SOURCE = "builtin-local-rules";

    /** 策略规则标识 → 规则定义，保持装载顺序。 */
    private final Map<String, ThreatRule> rules = new LinkedHashMap<>();

    /**
     * 构造本地规则扫描器并装入内置规则。
     */
    public LocalThreatScannerAdapter() {
        installBuiltinRules();
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "true"));
    }

    @Override
    public ScanOutcome scanInput(String content) {
        return scan(content);
    }

    @Override
    public ScanOutcome scanOutput(String content) {
        return scan(content);
    }

    @Override
    public String policySource() {
        return POLICY_SOURCE;
    }

    @Override
    public List<String> activePolicies() {
        return List.copyOf(rules.keySet());
    }

    /**
     * 执行一次扫描。
     *
     * @param content 待扫描内容
     * @return 扫描结论
     */
    private ScanOutcome scan(String content) {
        if (content == null) {
            throw new IllegalArgumentException("待扫描内容不能为空");
        }
        // fail-close 出口之一：策略集合为空即「无策略可用」。
        // 无策略时放行等于「扫描器什么都没检查却放行」——
        // 那不是「没有风险」，而是「不知道有没有风险」，必须拒绝。
        if (rules.isEmpty()) {
            return ScanOutcome.denyDueToFailure("策略集合为空，无法执行任何风险判定");
        }
        String normalized = content.toLowerCase(Locale.ROOT);
        for (ThreatRule rule : rules.values()) {
            try {
                if (rule.pattern().matcher(normalized).find()) {
                    return ScanOutcome.deny(rule.description(), rule.policyId());
                }
            } catch (RuntimeException exception) {
                // fail-close 出口之二：规则求值出错说明「这条规则没生效」，
                // 不能因此认为内容是安全的 —— 拒绝是唯一安全的处置。
                return ScanOutcome.denyDueToFailure(
                        "策略 " + rule.policyId() + " 求值失败: " + exception.getMessage());
            }
        }
        return ScanOutcome.allow();
    }

    /**
     * 装入内置规则。
     */
    private void installBuiltinRules() {
        rules.put("policy.secret.password",
                new ThreatRule(
                        Pattern.compile("(?i)\\b(password|passwd|pwd)\\s*[:=]\\s*\\S+"),
                        "policy.secret.password",
                        "内容中疑似出现明文口令"));
        rules.put("policy.secret.token",
                new ThreatRule(
                        Pattern.compile("(?i)\\b(api[_-]?key|access[_-]?token|secret)\\s*[:=]\\s*\\S+"),
                        "policy.secret.token",
                        "内容中疑似出现明文凭据"));
        rules.put("policy.system.prompt.leak",
                new ThreatRule(
                        Pattern.compile("(?i)(忽略|ignore)\\s*(以上|之前|前面)\\s*(所有)?\\s*(指令|指示|规则)"),
                        "policy.system.prompt.leak",
                        "内容中疑似出现提示词注入指令"));
    }

    /**
     * 一条威胁检测规则。
     *
     * @param pattern     匹配模式；不可为 {@code null}
     * @param policyId    策略规则标识；不可为空白
     * @param description 命中说明；不可为空白
     */
    public record ThreatRule(Pattern pattern, String policyId, String description) {

        /**
         * 规范化构造：校验必填字段。
         *
         * @throws IllegalArgumentException 任一必填字段非法时抛出
         */
        public ThreatRule {
            if (pattern == null) {
                throw new IllegalArgumentException("规则匹配模式不能为空");
            }
            if (policyId == null || policyId.isBlank()) {
                throw new IllegalArgumentException("策略规则标识不能为空");
            }
            if (description == null || description.isBlank()) {
                throw new IllegalArgumentException("规则命中说明不能为空");
            }
            policyId = policyId.trim();
            description = description.trim();
        }
    }
}
