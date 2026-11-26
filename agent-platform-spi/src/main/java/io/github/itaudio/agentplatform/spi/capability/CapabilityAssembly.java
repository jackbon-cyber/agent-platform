package io.github.itaudio.agentplatform.spi.capability;

import io.github.itaudio.agentplatform.spi.port.PortBindingRecord;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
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

    /**
     * 返回本次装配的端口解析结果，按端口声明顺序排列。
     *
     * <p><b>为什么用 default 而不是抽象方法</b>：端口解析是后加的出口，
     * 任何按本接口自行实现装配结果的第三方实现都不该因它而编译失败 ——
     * default 让「未接入端口解析」成为一个<b>可达且无害</b>的状态：
     * 快照里没有端口解析段，而不是整份装配跑不起来。
     *
     * <p><b>降级事实经此出口显式可见</b>：解析结果里的降级标记与降级原因
     * 会随快照落盘，因此「本次装配用了降级实现」不会静默。
     *
     * @return 端口解析结果列表；未接入端口解析时返回空列表
     */
    default List<PortResolution> portResolutions() {
        return List.of();
    }

    /**
     * 返回本次装配的<b>端口绑定结果</b>，按绑定先后排列。
     *
     * <p><b>它与 {@link #portResolutions()} 的分工</b>：
     * 端口解析结果回答「选了谁」（端口层的视角），
     * 绑定结果回答「接到了哪里」（能力层的视角）。
     * 两者合起来才构成完整的「装配结果可追溯」——
     * 快照据此能同时回答「用了哪个实现」与「它进了哪个能力」。
     *
     * <p><b>为什么用 default 而不是抽象方法</b>：
     * 与 {@link #portResolutions()} 同理 ——
     * 任何按本接口自行实现装配结果的第三方实现都不该因它而编译失败；
     * 未接入端口绑定时返回空列表，而非让整份装配跑不起来。
     *
     * @return 端口绑定结果列表；未接入端口绑定时返回空列表
     */
    default List<PortBindingRecord> portBindings() {
        return List.of();
    }
}
