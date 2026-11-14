package com.company.bj.agent.platform.spi.governance;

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
    RUN_FAILED
}
