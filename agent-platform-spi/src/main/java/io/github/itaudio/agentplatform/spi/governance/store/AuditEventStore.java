package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import java.time.Instant;
import java.util.List;

/**
 * 审计事件存储契约 —— <b>只追加、不可修改、不可删除</b>。
 *
 * <p><b>为什么用「接口里没有方法」来保证不可篡改</b>：
 * 审计数据一旦可以被修改或删除，「审计不可篡改」就只是一句承诺。
 * 这里通过<b>结构性保证</b>落地 ——
 * 本接口<b>只提供追加与检索</b>，不提供 update / delete / remove / clear。
 * 实现方想改也改不了：它没有可调用的方法。
 * 守护测试 {@code GovernanceSpiPurityTest} 反射扫描本接口，
 * 一旦有人加了修改类方法，测试即失败。
 *
 * <p><b>租户隔离由实现负责</b>：
 * 本接口的方法<b>不接收 tenantId</b> ——
 * 租户口径由实现内部的 {@code TenantFilter} 决定。
 * 理由：若由调用方传 tenantId，调用方就可能传错，
 * 而「把 A 租户的审计写进 B 租户」是那种能悄悄发生的事故。
 * 不给它参数，就不给它犯错的机会。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台契约类型。
 *
 * <p><b>为什么本契约不继承 {@code CapabilityAware}</b>：
 * 本接口是<b>治理面存储契约</b>，不是<b>可插拔端口</b>。
 * 治理面契约描述的是「审计数据必须如何被保存」——
 * 这条底线不随部署环境变化，因此不需要能力声明与降级语义。
 * 真正的端口是 {@code AuditSinkPort}，由它承载能力维度与降级身份。
 */
public interface AuditEventStore {

    /**
     * 追加一条审计事件。
     *
     * <p><b>追加即不可撤销</b>：本方法只增加记录，不修改既有记录。
     *
     * @param event 审计事件；不可为 {@code null}
     * @throws IllegalArgumentException 事件为 {@code null} 时抛出
     */
    void append(AuditEvent event);

    /**
     * 检索审计事件。
     *
     * <p><b>全部条件均可为空，表示不施加该维度过滤</b>：
     * 检索是「按需收窄」，不是「必须全给」——
     * 调用方只关心某个动作时，其余参数传 {@code null} 即可。
     *
     * <p><b>返回结果按时间升序</b>：时间有序是审计检索的硬要求。
     *
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 匹配的审计事件列表，按时间升序；无匹配时返回空列表
     */
    List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to);

    /**
     * 返回当前口径下的审计事件总数。
     *
     * @return 审计事件总数
     */
    long count();
}
