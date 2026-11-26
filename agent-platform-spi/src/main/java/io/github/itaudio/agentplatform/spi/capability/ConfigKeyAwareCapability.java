package io.github.itaudio.agentplatform.spi.capability;

import java.util.Set;

/**
 * 能力配置键生效性声明 —— 能力实现用它声明「自己实际读取了哪些配置键」。
 *
 * <p><b>为什么需要这道契约</b>：
 * 配置键进了 {@code CapabilityConfigSchema}、进了 README 的键表，
 * 却<b>从不改变任何可观测行为</b> —— 这是连续多轮复审反复打回的核心缺陷形态。
 * 逐个人肉审查必然漏（已经漏过
 * {@code permission.timeoutSeconds}、{@code memory.*.store}、
 * {@code rag.generic.provider}、{@code sandbox.artifactTargets}、
 * {@code sandbox.idleTimeoutSeconds} 等一批键）。
 *
 * <p><b>声明式而非人工比对</b>：能力实现把「我读取了哪些键」写成
 * 一组 {@code CONFIG_*} 常量并汇总到 {@link #effectiveConfigKeys()}。
 * 自动化守护随后做双向比对：
 * <ul>
 *   <li>schema 里有、实现没声明 → <b>违规</b>（键登记了却从不生效）；</li>
 *   <li>实现声明了、schema 里没有 → <b>违规</b>（声明了却无处可配）。</li>
 * </ul>
 * 新增能力时若忘记声明，守护会立刻报出 —— 不再依赖人眼。
 *
 * <p><b>零框架依赖</b>：只用 JDK 类型与 {@link Set}。
 */
public interface ConfigKeyAwareCapability {

    /**
     * 返回本能力实际读取、且会影响可观测行为的配置键集合。
     *
     * <p>实现必须返回该能力在 {@code CapabilityConfigSchema} 中登记的键的**完整集合** ——
     * 少报一个会被守护判为「登记了却从不生效」，
     * 多报一个会被守护判为「声明了却无处可配」。
     *
     * <p>返回集合应当是<b>不可变</b>的。
     *
     * @return 生效的配置键集合；不读任何配置键的能力返回空集合
     */
    Set<String> effectiveConfigKeys();
}
