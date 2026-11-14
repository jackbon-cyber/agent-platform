package com.company.bj.agent.platform.spi.capability;

import com.company.bj.agent.platform.spi.prompt.PromptFragment;
import java.util.List;

/**
 * 已装配能力的聚合结果 —— 表示"一次装配"的结果。
 *
 * <p>本接口<b>不是</b>审计快照：审计快照是独立契约
 * （{@code spi.audit.AssemblySnapshot}），经快照存储通道持久化与查询。
 */
public interface CapabilityAssembly {

    /**
     * 返回本次装配进来的能力，按装配顺序排列。
     *
     * @return 能力列表
     */
    List<AgentCapability> capabilities();

    /**
     * 返回本次装配使用的构建器。
     *
     * @return 构建器
     */
    AgentBuilder builder();

    /**
     * 返回本次装配收集到的提示词片段，按贡献先后排列。
     *
     * @return 提示词片段列表
     */
    List<PromptFragment> promptFragments();
}
