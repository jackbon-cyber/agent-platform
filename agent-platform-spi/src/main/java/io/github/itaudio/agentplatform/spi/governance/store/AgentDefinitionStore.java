package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.AgentDefinition;
import java.util.List;
import java.util.Optional;

/**
 * 智能体定义存储 SPI。
 *
 * <p><b>本接口的方法签名里没有租户参数</b> —— 这是刻意的。
 * 租户过滤<b>不在调用方手里</b>：实现方在执行时一律按当前上下文注入
 * （经 {@code TenantResolver}），因此业务代码<b>没有</b>传入租户的机会，
 * "忘了传"这种导致跨租户泄露的情形在类型层面就不存在。
 *
 * <p>实现方<b>必须</b>：
 * <ul>
 *   <li>以 {@code tenantId} 参与唯一性约束与索引；</li>
 *   <li>在每次读写时按当前上下文注入租户过滤；</li>
 *   <li>对跨租户数据一律<b>不返回</b>（不是返回后再过滤，而是查询期就不命中）。</li>
 * </ul>
 *
 * <p>本期默认实现为进程内存储；替换为数据库实现时，本接口签名无需改动。
 */
public interface AgentDefinitionStore {

    /**
     * 登记一个智能体定义（身份）。
     *
     * @param definition 定义实体
     * @return 被同租户同名既有定义覆盖掉的旧定义；无覆盖时为空
     */
    Optional<AgentDefinition> save(AgentDefinition definition);

    /**
     * 按名称查询定义。
     *
     * @param name 智能体名称
     * @return 当前租户下的定义；不存在或属其它租户时为空
     */
    Optional<AgentDefinition> findByName(String name);

    /**
     * 列出当前租户下的全部定义。
     *
     * @return 定义列表；跨租户数据不会出现在其中
     */
    List<AgentDefinition> listAll();

    /**
     * 删除定义。
     *
     * @param name 智能体名称
     * @return 是否确实删除了
     */
    boolean deleteByName(String name);
}
