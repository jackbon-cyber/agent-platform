package io.github.itaudio.agentplatform.spi.capability;

/**
 * 可插拔能力契约。
 */
public interface AgentCapability {

    String id();

    default java.util.Set<String> requires() {
        return java.util.Set.of();
    }

    default java.util.Set<String> conflictsWith() {
        return java.util.Set.of();
    }

    /**
     * 装配开始时的重置钩子 —— 每次装配开始前，对<b>全部已注册</b>能力调用一次。
     *
     * <p><b>为什么需要它</b>：能力实例在注册表里是<b>长期存活</b>的对象，
     * 而装配可以反复发生（同一份定义连续装配两次、或先声明后移除再装配）。
     * 能力若在 {@link #apply} 中置位「本次已装配」这类状态，
     * 该状态就会<b>跨装配残留</b> ——
     * 上一次被声明过，下一次没被声明，读写入口却仍然可用，
     * 于是「未声明的记忆层不产生任何读写行为」这条约束就被破坏了。
     *
     * <p>本钩子让能力在每次装配开始时回到「未装配」状态，
     * 只有本次被声明的能力才会经 {@link #apply} 重新置位。
     *
     * <p><b>调用时机</b>：由能力注册表在每次装配开始时调用一次，
     * 覆盖<b>全部已注册</b>能力 —— 不只是本次声明的那几个。
     * 因此「本次未声明」与「上次声明过」的能力都会被复位。
     *
     * <p><b>失败路径的语义</b>：装配过程中若任一能力的
     * {@link #validate} 或 {@link #apply} 抛出异常，装配整体失败。
     * 注册表<b>保证</b>：失败之后<b>全部已注册</b>能力都处于
     * 「未装配」态 —— 也就是说本钩子会被<b>再调用一次</b>，
     * 于是所有能力（包括失败前已 {@code apply} 成功的那几个）
     * 一致回到「未装配」态，不留下「半装配」的污染。
     *
     * <p><b>实现方的义务</b>：本钩子必须把能力的<b>全部</b>装配期状态
     * 复位为「未装配」—— 不是只复位一部分。
     * 实现方<b>不</b>需要知道本次装配是否会失败：
     * 无论成功还是失败，本钩子被调用后能力都处于「未装配」态，
     * 区别只在于成功路径下随后会有 {@link #apply} 把被声明的能力置为「已装配」。
     *
     * <p><b>默认实现为空</b>：无状态的能力无需任何动作。
     */
    default void onAssemblyStart() {
    }

    void validate(CapabilityContext context);

    void apply(CapabilityContext context, AgentBuilder builder);
}
