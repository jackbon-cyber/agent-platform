package io.github.itaudio.agentplatform.spi.guardrails;

import java.util.List;
import java.util.Locale;

/**
 * 风险分级规则 —— 集中定义，可审查、可穷举。
 *
 * <p><b>为什么集中</b>：
 * 把判断写在调用点（{@code if (tool.equals("email"))}）必然遗漏，
 * 而且没人能回答「到底哪些动作需要审批」。规则表可以被测试逐条覆盖。
 *
 * <p><b>判定顺序</b>：高危 → 需审批 → 只读。
 * 认不出来的动作<b>默认需审批</b>：默认只读会让一个陌生的写操作直接放行，
 * 而一次无法撤销的误操作代价远大于多问一句。
 */
public final class RiskRule {

    /** 不可撤销动作的关键词：命中即高危。 */
    private static final List<String> HIGH_RISK_MARKERS = List.of(
            "delete", "drop", "purge", "transfer", "refund", "payment", "wire");

    /** 有副作用动作的关键词：命中即需审批。 */
    private static final List<String> APPROVAL_MARKERS = List.of(
            "send", "email", "sms", "notify", "update", "create", "write",
            "insert", "post", "put", "mutate", "execute", "run");

    /** 只读动作的关键词。 */
    private static final List<String> READ_ONLY_MARKERS = List.of(
            "read", "get", "list", "search", "query", "find", "fetch", "describe",
            "export", "download", "view", "inspect");

    private RiskRule() {
    }

    /**
     * 判定风险级别。
     *
     * <p><b>未知工具默认需审批</b>：默认只读会让一个陌生的写操作直接放行。
     * 默认需审批只多问一句，代价远小于一次无法撤销的误操作。
     *
     * @param toolId     工具标识
     * @param actionType 动作类型（可为 {@code null}）
     * @return 风险级别
     */
    public static ToolRiskLevel levelOf(String toolId, String actionType) {
        String normalized = normalize(toolId, actionType);

        if (matches(normalized, HIGH_RISK_MARKERS)) {
            return ToolRiskLevel.HIGH_RISK;
        }
        if (matches(normalized, APPROVAL_MARKERS)) {
            return ToolRiskLevel.REQUIRES_APPROVAL;
        }
        if (matches(normalized, READ_ONLY_MARKERS)) {
            return ToolRiskLevel.READ_ONLY;
        }
        // 认不出来就不要放行。
        return ToolRiskLevel.REQUIRES_APPROVAL;
    }

    /**
     * 判定理由（可读，用于审计）。
     *
     * @param toolId     工具标识
     * @param actionType 动作类型
     * @return 理由
     */
    public static String reasonOf(String toolId, String actionType) {
        String normalized = normalize(toolId, actionType);
        ToolRiskLevel level = levelOf(toolId, actionType);
        return switch (level) {
            case HIGH_RISK -> "「" + normalized + "」命中不可撤销动作（删除/转账/退款/支付），必须人工批准并留痕";
            case REQUIRES_APPROVAL -> "「" + normalized + "」有副作用或无法识别，必须人工批准";
            case READ_ONLY -> "「" + normalized + "」只读，无副作用";
        };
    }

    /**
     * 归一化：小写、连字符转下划线。
     *
     * @param toolId     工具标识
     * @param actionType 动作类型
     * @return 归一化文本
     */
    private static String normalize(String toolId, String actionType) {
        String combined = (toolId == null ? "" : toolId) + "_" + (actionType == null ? "" : actionType);
        return combined.toLowerCase(Locale.ROOT).replace('-', '_').replace('.', '_');
    }

    /**
     * 是否命中关键词。
     *
     * @param text     归一化文本
     * @param markers  关键词
     * @return 命中返回 {@code true}
     */
    private static boolean matches(String text, List<String> markers) {
        return markers.stream().anyMatch(text::contains);
    }
}
