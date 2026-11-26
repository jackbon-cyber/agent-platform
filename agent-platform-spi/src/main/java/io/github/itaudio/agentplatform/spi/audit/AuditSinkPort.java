package io.github.itaudio.agentplatform.spi.audit;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;

/**
 * 审计落地端口 —— 第 16 层（治理体系）的可插拔边界。
 *
 * <p><b>它继承既有的 {@link AuditEventStore}，而不是另立一套</b>：
 * {@code AuditEventStore} 已经把「只追加、不可修改、不可删除」这条
 * 治理底线固化成了<b>结构性保证</b>（接口里没有 update / delete），
 * 而第 16 层要的正是这个能力。
 * 另起一套审计存储，只会让平台出现两个语义相同却行为不同的审计出口 ——
 * 一个能改、一个不能改时，「审计不可篡改」这句话就不再成立。
 *
 * <p><b>本端口只补一件事：归档</b>。
 * 审计数据不能无限增长，但也不能被删除 ——
 * 于是需要「从活动区移到归档区」这一步。
 * 归档<b>不是删除</b>：归档后记录仍可查，只是搬到了更冷的地方。
 *
 * <p><b>「记录什么」由调用方决定，「记录成什么样」由本端口保证</b>：
 * 端口保证的是<b>不可篡改 + 可检索 + 可归档</b>三件事；
 * 至于某次操作算哪一种 {@link AuditAction}，由调用方在记录时选定 ——
 * 端口不替业务方决定什么该被审计。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台契约类型。
 */
public interface AuditSinkPort extends AuditEventStore, CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "audit.sink";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 归档指定时间之前产生的审计事件。
     *
     * <p><b>为什么按时间归档而不是按条数</b>：
     * 审计留存期是<b>合规口径</b>（留存多少天），
     * 而条数只是容量口径 ——
     * 「留存 90 天」不能用「保留最近 10 万条」近似，
     * 后者在流量突增时会丢掉不到 90 天的事件。
     *
     * <p><b>归档不得丢记录</b>：实现 SHALL 把被归档的事件移入可检索的归档区，
     * 而不是丢弃。
     *
     * @param before 归档水位线（不含）；该时刻之前的事件被归档；不可为 {@code null}
     * @return 本次归档的事件数
     * @throws AuditSinkException 归档失败时抛出（错误须可定位）
     */
    int archiveBefore(Instant before);

    /**
     * 检索归档区中的审计事件。
     *
     * <p><b>与 {@link #search} 的分工</b>：
     * {@code search} 查活动区，本方法查归档区。
     * 两者都不合并返回，是为了让「归档了多少、归档的是什么」一目了然 ——
     * 合并后调用方无法区分一条记录是在活动区还是归档区。
     *
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 归档事件列表，按时间升序
     * @throws AuditSinkException 检索失败时抛出（错误须可定位）
     */
    List<AuditEvent> searchArchived(
            String actor, String target, AuditAction action, Instant from, Instant to);

    /**
     * 返回归档区的事件总数。
     *
     * @return 归档事件总数
     * @throws AuditSinkException 读取失败时抛出（错误须可定位）
     */
    long archivedCount();

    /**
     * 审计落地端口的失败异常。
     *
     * <p><b>零技术栈</b>：本异常类型只携带字符串信息。
     */
    class AuditSinkException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public AuditSinkException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public AuditSinkException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
