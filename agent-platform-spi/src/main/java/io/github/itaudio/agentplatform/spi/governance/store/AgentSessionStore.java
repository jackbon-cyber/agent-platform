package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import java.util.List;
import java.util.Optional;

/**
 * 会话存储 SPI。
 *
 * <p>方法签名不含租户参数：租户过滤由实现方按当前上下文强制注入。
 *
 * <p><b>并发控制的责任在本层</b>：实现方须保证同一会话的并发请求被串行化
 * 或按配置拒绝 —— 这是"会话状态不错乱"的落点，
 * 上层业务代码只管"拿不到轮次就报错"，不自己发明锁。
 */
public interface AgentSessionStore {

    /**
     * 创建一个会话。
     *
     * @param session 会话实体
     * @return 创建后的会话实体
     */
    AgentSession create(AgentSession session);

    /**
     * 按会话标识查询。
     *
     * @param sessionId 会话标识
     * @return 当前租户下的会话；不存在或属其它租户时为空
     */
    Optional<AgentSession> find(String sessionId);

    /**
     * 更新会话状态。
     *
     * @param session 更新后的会话实体
     * @return 更新后的会话实体
     */
    AgentSession update(AgentSession session);

    /**
     * 列出当前租户下的全部会话。
     *
     * @return 会话列表
     */
    List<AgentSession> listAll();

    /**
     * 尝试取得某会话的<b>轮次占用</b>（同一时刻只允许一个请求持有）。
     *
     * <p><b>实现方必须保证</b>：同一会话在同一时刻至多有一个持有者。
     * 策略由实现方决定（排队等待或立即拒绝），
     * 但"至多一个"是硬约束 —— 这是会话状态不发生错乱的根据。
     *
     * @param sessionId 会话标识
     * @param waitMillis 愿意等待的最长时间；小于等于零表示不等待
     * @return 是否成功取得轮次
     */
    boolean tryAcquireTurn(String sessionId, long waitMillis);

    /**
     * 释放某会话的轮次占用。
     *
     * @param sessionId 会话标识
     */
    void releaseTurn(String sessionId);
}
