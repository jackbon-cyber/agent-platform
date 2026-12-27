package io.github.itaudio.agentplatform.spi.inbound;

import java.util.List;
import java.util.Optional;

/**
 * 对外投递存储端口 —— `SendToUser` 单一出口的顺序与去重事实源。
 *
 * <p><b>至少一次投递</b>：相同 `eventId` 的重复投递 MUST 返回既有记录而不递增序号；
 * 序号按会话单调递增，客户端按缺号重拉。
 */
public interface UserDeliveryStore {

    /**
     * 追加或幂等返回一条对外投递。
     *
     * @param eventId    投递事件标识
     * @param tenantId   租户标识
     * @param sessionId  会话标识
     * @param payload    投递正文（JSON 文本）
     * @param toolCallId 关联调用流水标识
     * @param createdAt  创建时刻
     * @return 已落库的投递事实
     */
    UserDelivery append(
            String eventId,
            String tenantId,
            String sessionId,
            String payload,
            String toolCallId,
            java.time.Instant createdAt);

    /**
     * 按会话分页读取序号大于 {@code afterSequence} 的投递。
     *
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param afterSequence 已见的最大序号；从 0 开始
     * @param limit         最多返回条数
     * @return 按序号升序的投递列表
     */
    List<UserDelivery> messages(String tenantId, String sessionId, long afterSequence, int limit);

    /**
     * 按投递事件标识查找既有记录。
     *
     * @param tenantId 租户标识
     * @param eventId  投递事件标识
     * @return 投递事实；不存在时为空
     */
    Optional<UserDelivery> findByEventId(String tenantId, String eventId);
}
