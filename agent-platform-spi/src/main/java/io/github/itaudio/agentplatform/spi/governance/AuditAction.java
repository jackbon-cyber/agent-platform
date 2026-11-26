package io.github.itaudio.agentplatform.spi.governance;

/**
 * 审计动作类型 —— 平台治理面的全量受审计动作。
 *
 * <p>集合覆盖规格要求的六类：定义变更、发布与回滚、共享授权、
 * 凭据变更、工具调用与权限拒绝、运行成败。
 */
public enum AuditAction {

    /** 智能体定义发生变更。 */
    DEFINITION_CHANGED,

    /** 发布了新版本。 */
    AGENT_PUBLISHED,

    /** 回滚到历史版本。 */
    AGENT_ROLLED_BACK,

    /** 版本被归档。 */
    AGENT_ARCHIVED,

    /** 共享授权给某主体。 */
    AGENT_SHARED,

    /** 凭据登记或轮换。 */
    CREDENTIAL_CHANGED,

    /** 工具被调用。 */
    TOOL_INVOKED,

    /** 工具调用被权限策略拒绝。 */
    PERMISSION_DENIED,

    /** 运行成功。 */
    RUN_SUCCEEDED,

    /** 运行失败。 */
    RUN_FAILED,

    /**
     * 配置发生变更。
     *
     * <p><b>为什么新增这个动作而不是复用既有动作</b>：
     * 配置变更是<b>影响全局行为</b>的动作 ——
     * 它不属于「智能体定义变更」（定义变更是某个智能体的事），
     * 也不属于「运行成败」（配置变更本身不是一次运行）。
     * 把它塞进既有动作会让审计检索失去判别力：
     * 「找出所有影响过生产环境的配置变更」这类问题将无法被精确回答。
     *
     * <p><b>为什么新增枚举常量是向后兼容的</b>：
     * 枚举新增常量不改变既有常量的取值与语义，
     * 既有持久化数据（按名字存储）仍然可读，
     * 既有分支逻辑（按常量做 switch）落入 default 分支时行为不变。
     */
    CONFIG_CHANGED
}
