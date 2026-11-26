package io.github.itaudio.agentplatform.spi.capability;

/**
 * 平台侧权限策略 —— 契约层的纯平台类型，零技术栈依赖。
 *
 * <p><b>取值词汇与配置契约一致</b>（R-T4-F4）：本枚举的三个取值与
 * {@code CapabilityConfigSchema.permission.defaultPolicy} 的合法取值集合
 * 完全一致 —— {@code ALLOW} / {@code REQUIRE_APPROVAL} / {@code DENY} ——
 * 用户按 schema 书写配置不会落空，也不存在两套词汇需要互相翻译。
 *
 * <p><b>各取值的语义</b>：
 * <ul>
 *   <li>{@link #ALLOW} —— <b>平台不额外设限</b>：平台侧不为该工具设置任何
 *       拒绝或询问规则，<b>但工具自身的自检仍然生效</b> ——
 *       工具若声明了自身的权限约束，平台放行不等于绕过工具自检。</li>
 *   <li>{@link #REQUIRE_APPROVAL} —— 需人工审批：每次调用该工具前
 *       要求人工确认，未获确认即不得执行。</li>
 *   <li>{@link #DENY} —— 平台<b>显式拒绝</b>：该工具的调用被平台直接拒绝，
 *       拒绝原因记录为「平台策略拒绝」，而非「用户不可用」。</li>
 * </ul>
 *
 * <p><b>逐工具策略与默认策略的关系</b>：逐工具策略的优先级<b>高于</b>默认策略 ——
 * 某工具出现在逐工具策略中时，其策略即为该工具的最终策略，不再回落到默认策略；
 * 未出现在逐工具策略中的工具才适用默认策略。
 *
 * <p><b>归属说明</b>：本类型位于 spi 层而非 adapter 层 ——
 * 它是<b>平台契约</b>（用户配置里写的词汇），不是框架接线细节。
 * 放在 spi 使纯 SPI 构建器替身也能表达同一套策略，而不必依赖 adapter。
 */
public enum PermissionPolicy {

    /**
     * 平台不额外设限 —— 平台侧不添加拒绝/询问规则。
     *
     * <p><b>注意</b>：这不是「无条件放行」。工具自身的权限自检仍然生效，
     * 工具可以基于自身约束否决调用。
     */
    ALLOW,

    /**
     * 需人工审批 —— 调用前要求人工确认。
     */
    REQUIRE_APPROVAL,

    /**
     * 平台显式拒绝 —— 调用被平台策略直接拒绝。
     */
    DENY;

    /**
     * 把配置中的策略取值解析为平台侧策略。
     *
     * @param raw 原始取值；大小写不敏感，允许首尾空白
     * @return 平台侧策略
     * @throws IllegalArgumentException 取值为空或不在合法集合内时抛出，
     *         异常消息包含合法取值集合
     */
    public static PermissionPolicy parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "权限策略取值不能为空，合法取值: " + legalValues());
        }
        String normalized = raw.trim().toUpperCase(java.util.Locale.ROOT);
        for (PermissionPolicy policy : values()) {
            if (policy.name().equals(normalized)) {
                return policy;
            }
        }
        throw new IllegalArgumentException(
                "权限策略取值非法: " + raw + "，合法取值: " + legalValues());
    }

    /**
     * 返回合法取值的可读集合（用于错误消息与 schema 对齐说明）。
     *
     * @return 合法取值集合
     */
    public static java.util.Set<String> legalValues() {
        return java.util.Arrays.stream(values())
                .map(Enum::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
