package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import java.util.List;

/**
 * 智能体共享关系存储 SPI。
 *
 * <p>共享关系是<b>记录</b>，不是临时状态 ——
 * 被授权主体据此反查可见范围，审计据此追溯授权动作。
 *
 * <p>方法签名不含租户参数：租户过滤由实现方按当前上下文强制注入。
 */
public interface AgentShareStore {

    /**
     * 记录一条共享关系。
     *
     * <p>同租户、同智能体、同版本、同被授权主体的重复共享视为同一关系的更新。
     *
     * @param share 共享关系实体
     */
    void save(AgentShare share);

    /**
     * 列出当前租户下共享给指定主体的全部关系。
     *
     * @param grantee 被授权主体标识
     * @return 共享关系列表
     */
    List<AgentShare> listByGrantee(String grantee);

    /**
     * 列出某智能体的全部共享关系。
     *
     * @param agentName 智能体名称
     * @return 共享关系列表
     */
    List<AgentShare> listByAgent(String agentName);
}
