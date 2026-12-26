package io.github.itaudio.agentplatform.spi.execution.store;

import io.github.itaudio.agentplatform.spi.execution.OutboxEvent;
import java.util.List;

/**
 * 发件箱存储 SPI。
 *
 * <p><b>{@link #append} 必须能与业务写入同事务</b>：
 * 这是「业务提交则事件必在」的唯一根据。
 * 实现方通过外部事务上下文参与调用方的事务，
 * 而不是自己开一个新事务（那样就会重新出现双写窗口）。
 *
 * <p>租户过滤由实现方按当前上下文强制注入。
 */
public interface OutboxStore {

    /**
     * 追加一条待投递事件。
     *
     * @param event 事件
     * @return 追加后的事件
     */
    OutboxEvent append(OutboxEvent event);

    /**
     * 取出待发送事件（按写入时刻升序）。
     *
     * @param limit 最多返回条数
     * @return 待发送事件列表
     */
    List<OutboxEvent> pending(int limit);

    /**
     * 标记已发送。
     *
     * @param eventId 事件标识
     * @param sentAt  发送时刻
     * @return 更新后的事件
     */
    OutboxEvent markSent(String eventId, java.time.Instant sentAt);

    /**
     * 记录一次投递失败（事件仍留在待发送集合）。
     *
     * @param eventId 事件标识
     * @return 更新后的事件
     */
    OutboxEvent markFailedAttempt(String eventId);
}
