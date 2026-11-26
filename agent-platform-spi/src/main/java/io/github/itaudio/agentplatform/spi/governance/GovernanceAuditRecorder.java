package io.github.itaudio.agentplatform.spi.governance;

/**
 * 治理面审计记录端口 —— 运行期动作进入审计中心的<b>唯一通道</b>。
 *
 * <p><b>为什么需要它</b>：9.9 要求审计覆盖「工具调用与权限拒绝、运行成败」。
 * 这些动作发生在<b>运行期</b>（runtime），而审计中心的服务实现落在
 * {@code server} 模块 —— 若 runtime 直接依赖 server 的服务实现，
 * 模块依赖方向就反了（server 依赖 runtime）。
 * 本端口把这条依赖倒过来：runtime 只认这个接口，
 * server 提供实现，装配时接上。
 *
 * <p><b>为什么不是一个「通用写入端点」</b>：本接口的语义是
 * 「平台在运行期发生了一件事，把它记进审计中心」，
 * 动作类型由平台侧的 {@link AuditAction} 枚举限定，
 * 不是「往里塞什么都能搜出来」。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 */
public interface GovernanceAuditRecorder {

    /**
     * 记录一条审计事件。
     *
     * @param actor  操作主体标识；不可为空白
     * @param action 动作类型；不可为 {@code null}
     * @param target 目标对象标识；不可为空白
     * @param result 执行结果；不可为 {@code null}
     * @param detail 细节描述；可为 {@code null}
     */
    void record(
            String actor, AuditAction action, String target, AuditResult result, String detail);
}
