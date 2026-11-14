package com.company.bj.agent.platform.spi.governance.store;

import com.company.bj.agent.platform.spi.governance.AuditEvent;
import com.company.bj.agent.platform.spi.governance.AuditAction;
import java.time.Instant;
import java.util.List;

/**
 * 审计事件存储 SPI —— <b>只追加，不可修改</b>。
 *
 * <p>本接口<b>没有</b> update / delete 操作：
 * 业务方想改审计记录也改不了 —— 这是"审计记录不应被业务方直接修改或删除"
 * 这条要求的结构性保证，而非靠自觉遵守的约定。
 *
 * <p>方法签名不含租户参数：租户过滤由实现方按当前上下文强制注入。
 */
public interface AuditEventStore {

    /**
     * 追加一条审计事件。
     *
     * @param event 审计事件实体
     */
    void append(AuditEvent event);

    /**
     * 检索审计事件。
     *
     * <p>三个条件均为<b>可选</b>：传 {@code null} 或空串表示该维度不限。
     * 结果<b>按时间升序</b>返回 —— 时间有序是审计检索的硬要求。
     *
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 审计事件列表，按时间升序
     */
    List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to);

    /**
     * 返回审计事件总数。
     *
     * @return 事件总数
     */
    long count();
}
