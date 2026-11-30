package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 闭环任务表注册表 —— 平台侧的<b>任务表选择</b>逻辑。
 *
 * <p><b>为什么需要它</b>：
 * {@code loop.task.table} 端口的实现（JDBC / 内存态）在端口层被解析出来，
 * 而闭环编排需要知道「当前部署生效的那张任务表是哪一个」。
 * 两者的契约一致（实现本身就是 {@link LoopTaskTablePort}），
 * 但实例要在装配期对号入座 —— 本注册表就是那个对号入座的地方。
 *
 * <p><b>与端口注册表的分工</b>：
 * 端口注册表回答「有哪些实现<b>可选</b>」，
 * 本注册表回答「当前部署<b>选中</b>了哪一个」。前者是候选集，后者是单选结果。
 *
 * <p><b>降级必须显式可见</b>：
 * 降级实现被选中时，降级标记与原因一并保留，
 * 使「线上悄悄降级了没人知道」这条铁律在任务表上同样成立。
 *
 * <p><b>为什么任务表是部署级而非智能体级</b>：
 * 四条 Loop 是<b>四个不同的智能体</b>，但它们共享<b>同一张任务表</b> ——
 * 任务表是它们之间的交接介质。
 * 若任务表按智能体装配，每个智能体都会得到自己的一份，
 * 「交接」就不存在了，闭环退化成四条互不相干的流水线。
 * 因此它是部署级设施。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link LoopTaskTablePort} 契约。
 */
public final class LoopTaskTableRegistry {

    /** 实现标识 → 任务表实现。 */
    private final Map<String, LoopTaskTablePort> tables = new LinkedHashMap<>();

    /** 部署级默认任务表 —— 由端口绑定阶段写入。 */
    private volatile LoopTaskTablePort deploymentDefault;

    /** 部署级默认任务表的实现标识 —— 与部署级默认任务表同时写入。 */
    private volatile String deploymentDefaultImplementationId;

    /** 部署级默认任务表是否为降级实现。 */
    private volatile boolean deploymentDefaultDegraded;

    /** 部署级默认任务表的降级原因。 */
    private volatile String deploymentDefaultDegradationReason;

    /**
     * 登记<b>部署级默认任务表</b> —— 端口绑定阶段写入。
     *
     * @param implementationId 实现标识；不可为空白
     * @param table            任务表实现；不可为 {@code null}
     * @param degraded         被登记的是否为降级实现
     * @param degradationReason 降级原因；未降级时可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopTaskTableRegistry registerDeploymentDefault(
            String implementationId,
            LoopTaskTablePort table,
            boolean degraded,
            String degradationReason) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("部署级默认任务表的实现标识不能为空");
        }
        if (table == null) {
            throw new IllegalArgumentException("部署级默认任务表不能为空");
        }
        this.deploymentDefault = table;
        this.deploymentDefaultImplementationId = implementationId.trim();
        this.deploymentDefaultDegraded = degraded;
        this.deploymentDefaultDegradationReason =
                degraded ? (degradationReason == null ? "降级实现" : degradationReason) : null;
        return this;
    }

    /**
     * 返回部署级默认任务表的实现标识。
     *
     * <p><b>为什么需要它</b>：
     * 降级说明要指名道姓地说「降级成了哪个实现」——
     * 只说「已降级」而不说「降级成了什么」，部署者仍然不知道该怎么处理。
     *
     * @return 实现标识；未接入端口绑定时返回空
     */
    public Optional<String> deploymentDefaultImplementationId() {
        return Optional.ofNullable(deploymentDefaultImplementationId);
    }

    /**
     * 返回部署级默认任务表。
     *
     * @return 部署级默认任务表；未接入端口绑定时返回空
     */
    public Optional<LoopTaskTablePort> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 返回部署级默认任务表的降级事实。
     *
     * <p><b>为什么单独提供这个出口</b>：
     * 「当前这张表是不是降级的」必须有一个<b>明确判据</b>，
     * 而不是靠调用方去比对实现类名 ——
     * 降级实现改名、换厂商后，类名比对就失效了，
     * 而降级事实必须继续可见。
     *
     * @return 降级返回 {@code true}；未接入端口绑定时返回 {@code false}
     */
    public boolean deploymentDefaultDegraded() {
        return deploymentDefaultDegraded;
    }

    /**
     * 返回部署级默认任务表的降级原因。
     *
     * @return 降级原因；未降级或未接入端口绑定时返回 {@code null}
     */
    public Optional<String> deploymentDefaultDegradationReason() {
        return Optional.ofNullable(deploymentDefaultDegradationReason);
    }

    /**
     * 登记一条任务表实现。
     *
     * @param implementationId 实现标识；不可为空白
     * @param table             任务表实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopTaskTableRegistry register(String implementationId, LoopTaskTablePort table) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("任务表实现标识不能为空");
        }
        if (table == null) {
            throw new IllegalArgumentException("任务表实现不能为空");
        }
        tables.put(implementationId.trim(), table);
        return this;
    }

    /**
     * 解析指定标识的任务表。
     *
     * <p><b>不可用即失败，不静默回退</b>：
     * 找不到时抛异常并列出已注册的标识 ——
     * 静默回退到任意一条会让「配置选了 JDBC，实际跑的是内存态」
     * 这类问题彻底无从察觉，而那恰恰是闭环最不能含糊的地方：
     * 状态丢在内存里，进程一退就没了。
     *
     * @param implementationId 实现标识；不可为空白
     * @return 任务表实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 该实现未注册时抛出
     */
    public LoopTaskTablePort resolve(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("任务表实现标识不能为空");
        }
        LoopTaskTablePort table = tables.get(implementationId.trim());
        if (table == null) {
            throw new IllegalStateException(
                    "配置的任务表实现在当前环境不可用: " + implementationId
                            + "，已注册的可用实现: " + tables.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return table;
    }

    /**
     * 查找指定标识的任务表，不抛异常。
     *
     * @param implementationId 实现标识；不可为空白
     * @return 任务表实现；未注册时返回空
     */
    public Optional<LoopTaskTablePort> find(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(tables.get(implementationId.trim()));
    }

    /**
     * 返回全部已注册的实现标识。
     *
     * @return 实现标识集合
     */
    public java.util.Set<String> registeredImplementationIds() {
        return java.util.Set.copyOf(tables.keySet());
    }
}
