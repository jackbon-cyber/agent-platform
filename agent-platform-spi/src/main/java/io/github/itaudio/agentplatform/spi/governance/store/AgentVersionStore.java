package io.github.itaudio.agentplatform.spi.governance.store;

import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.util.List;
import java.util.Optional;

/**
 * 智能体版本存储 SPI。
 *
 * <p>与 {@link AgentDefinitionStore} 同理：方法签名不含租户参数，
 * 租户过滤由实现方按当前上下文强制注入。
 *
 * <p><b>同名称多版本共存</b>：唯一键为 {@code (tenantId, agentName, version)}。
 * 发布新版本不覆盖旧版本 —— 旧版本始终可查，这是回滚的前提。
 */
public interface AgentVersionStore {

    /**
     * 登记一个版本。
     *
     * @param version 版本实体
     * @return 被覆盖掉的旧版本；无覆盖时为空
     */
    Optional<AgentVersion> save(AgentVersion version);

    /**
     * 按名称与版本号查询。
     *
     * @param agentName 智能体名称
     * @param version   版本号
     * @return 当前租户下的版本；不存在或属其它租户时为空
     */
    Optional<AgentVersion> find(String agentName, String version);

    /**
     * 列出某名称下的全部版本，按登记顺序。
     *
     * @param agentName 智能体名称
     * @return 版本列表（含已归档版本）；跨租户数据不会出现在其中
     */
    List<AgentVersion> listByAgent(String agentName);

    /**
     * 列出某名称下未归档的版本。
     *
     * @param agentName 智能体名称
     * @return 未归档版本列表
     */
    List<AgentVersion> listActive(String agentName);
}
