package io.github.itaudio.agentplatform.spi.inbound;

/**
 * 渠道事件存储端口 —— 去重事实源。
 *
 * <p><b>唯一约束由存储层原子保证</b>：先查后插在并发下存在窗口，
 * 因此实现 MUST 使用唯一约束并在冲突时返回既有事件，而不是抛错或新建第二条。
 * 内存实现与 PostgreSQL 实现 SHALL 通过同一组契约测试。
 */
public interface InboundEventStore {

    /**
     * 登记一条渠道事件。
     *
     * @param event 渠道事件；不可为 {@code null}
     * @return 登记结果与是否重复投递标记
     */
    InboundEventRegistration register(InboundEvent event);
}
