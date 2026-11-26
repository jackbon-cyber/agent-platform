package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import java.time.Instant;
import java.util.List;

/**
 * 会话事件存储 SPI。
 *
 * <p>事件是<b>追加</b>的：没有更新与删除操作 —— 会话续用时新增事件，
 * 此前的事件原样保留。
 *
 * <p>方法签名不含租户参数：租户过滤由实现方按当前上下文强制注入。
 */
public interface SessionEventStore {

    /**
     * 追加一条会话事件。
     *
     * @param event 会话事件实体
     */
    void append(SessionEvent event);

    /**
     * 列出某会话的全部事件，按序号升序。
     *
     * @param sessionId 会话标识
     * @return 事件列表（含历史事件）
     */
    List<SessionEvent> listBySession(String sessionId);

    /**
     * 列出某会话在指定时间范围内的事件，按序号升序。
     *
     * @param sessionId 会话标识
     * @param from      起始时刻（含）；可为 {@code null} 表示不限
     * @param to        结束时刻（含）；可为 {@code null} 表示不限
     * @return 事件列表
     */
    List<SessionEvent> listBySessionInRange(String sessionId, Instant from, Instant to);

    /**
     * 返回某会话当前的下一个事件序号。
     *
     * <p>序号在会话内单调递增且从 1 开始 —— 实现方须据此分配，
     * 使"此前的事件"与"本次新增的记录"可区分。
     *
     * @param sessionId 会话标识
     * @return 下一个可用的序号
     */
    long nextSequence(String sessionId);
}
