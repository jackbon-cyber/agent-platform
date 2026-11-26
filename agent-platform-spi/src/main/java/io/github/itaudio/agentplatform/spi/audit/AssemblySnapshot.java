package io.github.itaudio.agentplatform.spi.audit;

import io.github.itaudio.agentplatform.spi.port.PortBindingRecord;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 装配审计快照 —— 一次<b>成功</b>装配的可审计留痕。
 *
 * <p>快照与 {@link AssemblyFailure} 是<b>独立契约</b>，不复用能力装配结果对象：
 * 前者记录"装配成了什么"，后者记录"装配为什么失败"。
 *
 * <p><b>端口解析段是后加的，向后兼容靠「分量放末尾 + 重载构造器」保住</b>：
 * 既有六分量构造调用点（{@code AgentAssembler} 是全仓唯一一处）
 * 继续编译，既有快照 JSON 继续可反序列化 —— 审计留痕不能因为
 * 多记一段就断掉。新增分量对 Jackson 亦无害：
 * 旧 JSON 里没有 {@code portResolutions} 时它取缺省空列表。
 *
 * <p><b>端口绑定段与解析段同构</b>：
 * 解析段回答「选了谁」（端口层视角），
 * 绑定段回答「接到了哪里」（能力层视角）。
 * 两者合起来才能回答「这次装配到底用哪个实现、它进了哪个能力」。
 *
 * @param agentId 智能体标识（取自定义的身份元数据）
 * @param specVersion 定义版本（取自定义的身份元数据）
 * @param enabledCapabilities 已启用能力标识集合
 * @param effectiveModel 实际生效的模型标识
 * @param timeouts 各项超时设定；键为超时项名称，值为时长
 * @param assembledAt 装配时间戳
 * @param portResolutions 本次装配的端口解析结果；缺省时视为空列表
 * @param portBindings 本次装配的端口绑定结果；缺省时视为空列表
 */
public record AssemblySnapshot(
        String agentId,
        String specVersion,
        Set<String> enabledCapabilities,
        String effectiveModel,
        Map<String, Duration> timeouts,
        Instant assembledAt,
        List<PortResolution> portResolutions,
        List<PortBindingRecord> portBindings) {

    /**
     * 规范化构造：集合与映射缺省时补齐为空集合，避免 null 出现在本该非空的字段上。
     *
     * <p><b>端口解析段同样补齐为空列表</b>：它会被写进快照并落盘，
     * 一个 {@code null} 会在快照反序列化时炸掉 ——
     * 而那时的报错信息与真正的装配问题无关。
     */
    public AssemblySnapshot {
        enabledCapabilities = enabledCapabilities == null ? Set.of() : Set.copyOf(enabledCapabilities);
        timeouts = timeouts == null ? Map.of() : Map.copyOf(timeouts);
        portResolutions = portResolutions == null ? List.of() : List.copyOf(portResolutions);
        portBindings = portBindings == null ? List.of() : List.copyOf(portBindings);
    }

    /**
     * 兼容旧的六分量构造 —— 未记录端口解析段的历史调用点继续可用。
     *
     * <p><b>为什么要有这个重载</b>：本 record 是已发布契约的一部分，
     * 既有调用方按六分量构造快照；新增分量若不提供重载，
     * 它们就得全部改一遍 —— 而那对「快照多记一段端口解析结果」这件事毫无必要。
     *
     * @param agentId 智能体标识
     * @param specVersion 定义版本
     * @param enabledCapabilities 已启用能力标识集合
     * @param effectiveModel 实际生效的模型标识
     * @param timeouts 各项超时设定
     * @param assembledAt 装配时间戳
     */
    public AssemblySnapshot(
            String agentId,
            String specVersion,
            Set<String> enabledCapabilities,
            String effectiveModel,
            Map<String, Duration> timeouts,
            Instant assembledAt) {
        this(agentId, specVersion, enabledCapabilities, effectiveModel, timeouts, assembledAt, List.of());
    }

    /**
     * 兼容旧的七分量构造 —— 未记录端口绑定段的历史调用点继续可用。
     *
     * @param agentId 智能体标识
     * @param specVersion 定义版本
     * @param enabledCapabilities 已启用能力标识集合
     * @param effectiveModel 实际生效的模型标识
     * @param timeouts 各项超时设定
     * @param assembledAt 装配时间戳
     * @param portResolutions 端口解析结果
     */
    public AssemblySnapshot(
            String agentId,
            String specVersion,
            Set<String> enabledCapabilities,
            String effectiveModel,
            Map<String, Duration> timeouts,
            Instant assembledAt,
            List<PortResolution> portResolutions) {
        this(agentId, specVersion, enabledCapabilities, effectiveModel, timeouts,
                assembledAt, portResolutions, List.of());
    }
}
