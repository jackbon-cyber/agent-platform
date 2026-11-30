package io.github.itaudio.agentplatform.loop;

import io.github.itaudio.agentplatform.core.capability.loop.FailureCategory;
import io.github.itaudio.agentplatform.core.capability.loop.FailureClassifier;
import io.github.itaudio.agentplatform.core.capability.loop.FailureObservation;
import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopOrchestrator;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableService;
import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.loop.LoopLine;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import java.util.List;
import java.util.Optional;

/**
 * 闭环门面 —— 平台侧使用闭环能力的<b>单一入口</b>。
 *
 * <p><b>为什么需要门面而不是直接用编排器</b>：
 * 编排器（{@link LoopOrchestrator}）回答的是「状态怎么流转」，
 * 它<b>不</b>回答「这次流转用的是哪张任务表」「提单提到哪个 Git 平台」。
 * 后两个问题的答案来自<b>部署配置</b> ——
 * 门面把「部署选中的实现」与「编排逻辑」接在一起，
 * 于是调用方不必自己去拼「编排器 + 任务表端口 + Git 平台端口」这三个东西。
 *
 * <p><b>为什么门面持有的是注册表而不是端口实例</b>：
 * 端口实例是<b>装配期</b>的产物 —— 端口解析发生在智能体装配时，
 * 而门面作为 Spring Bean 在容器启动时就被创建。
 * 若门面在构造时抓取端口实例，它抓到的必然是「还没装配」的空气。
 * 因此门面持有注册表，<b>在每次调用时按需取当前生效的实现</b>。
 *
 * <p><b>为什么编排器不作为字段持有</b>：
 * 编排器在构造时就要绑定一个具体的任务表服务，
 * 而任务表服务又要绑定一个具体的任务表端口 ——
 * 那正是「启动时尚未装配」的同一个难题。
 * 因此门面在每次调用时按需构造编排器：
 * 编排器是<b>无状态</b>的规则对象，重建成本极低，
 * 而正确性不依赖任何缓存。
 *
 * <p><b>为什么门面不复制编排逻辑</b>：
 * 状态流转规则只在 {@link LoopTaskTableService} 与
 * {@link LoopOrchestrator} 里存在一份 ——
 * 复制会让两处状态机的行为开始漂移。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class LoopClosureFacade {

    /** 任务表注册表 —— 部署选中的任务表落点。 */
    private final LoopTaskTableRegistry taskTableRegistry;

    /** Git 平台注册表 —— 部署选中的 Git 平台落点。 */
    private final LoopGitPlatformRegistry gitPlatformRegistry;

    /** 失败分类器 —— 把失败观察映射为分类。 */
    private final FailureClassifier failureClassifier;

    /**
     * 以两个注册表构造门面。
     *
     * @param taskTableRegistry   任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopClosureFacade(
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        this(taskTableRegistry, gitPlatformRegistry, new FailureClassifier());
    }

    /**
     * 以两个注册表与失败分类器构造门面。
     *
     * @param taskTableRegistry   任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @param failureClassifier   失败分类器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopClosureFacade(
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry,
            FailureClassifier failureClassifier) {
        if (taskTableRegistry == null) {
            throw new IllegalArgumentException("任务表注册表不能为空");
        }
        if (gitPlatformRegistry == null) {
            throw new IllegalArgumentException("Git 平台注册表不能为空");
        }
        if (failureClassifier == null) {
            throw new IllegalArgumentException("失败分类器不能为空");
        }
        this.taskTableRegistry = taskTableRegistry;
        this.gitPlatformRegistry = gitPlatformRegistry;
        this.failureClassifier = failureClassifier;
    }

    /**
     * 返回当前部署生效的任务表端口。
     *
     * @return 任务表端口；未接入端口绑定时返回空
     */
    public Optional<LoopTaskTablePort> taskTable() {
        return taskTableRegistry.deploymentDefault();
    }

    /**
     * 返回当前部署生效的 Git 平台端口。
     *
     * @return Git 平台端口；未接入端口绑定时返回空
     */
    public Optional<GitPlatformPort> gitPlatform() {
        return gitPlatformRegistry.deploymentDefault();
    }

    /**
     * 返回任务表是否为降级实现。
     *
     * @return 降级返回 {@code true}；未接入端口绑定时返回 {@code false}
     */
    public boolean taskTableDegraded() {
        return taskTableRegistry.deploymentDefaultDegraded();
    }

    /**
     * 返回当前生效的任务表实现标识。
     *
     * <p><b>为什么必须能说出「降级成了哪个实现」</b>：
     * 只说「已降级」而不说「降级成了什么」，
     * 部署者仍然不知道该怎么办 ——
     * 而「配置选了 JDBC，实际跑的是内存态」这类问题，
     * 定位的第一步就是确认实际生效的实现标识。
     *
     * @return 实现标识；未接入端口绑定时返回空
     */
    public Optional<String> taskTableImplementationId() {
        return taskTableRegistry.deploymentDefaultImplementationId();
    }

    /**
     * 返回任务表的降级原因。
     *
     * @return 降级原因；未降级或未接入端口绑定时返回空
     */
    public Optional<String> taskTableDegradationReason() {
        return taskTableRegistry.deploymentDefaultDegradationReason();
    }

    /**
     * 返回当前生效的 Git 平台实现标识。
     *
     * @return 实现标识；未接入端口绑定时返回空
     */
    public Optional<String> gitPlatformImplementationId() {
        return gitPlatformRegistry.deploymentDefaultImplementationId();
    }

    /**
     * 返回 Git 平台的降级原因。
     *
     * @return 降级原因；未降级或未接入端口绑定时返回空
     */
    public Optional<String> gitPlatformDegradationReason() {
        return gitPlatformRegistry.deploymentDefaultDegradationReason();
    }

    /**
     * 返回 Git 平台是否为降级实现。
     *
     * @return 降级返回 {@code true}；未接入端口绑定时返回 {@code false}
     */
    public boolean gitPlatformDegraded() {
        return gitPlatformRegistry.deploymentDefaultDegraded();
    }

    /**
     * 推进任务项到目标状态。
     *
     * @param taskId         任务项标识；不可为空白
     * @param role           发起推进的角色；不可为 {@code null}
     * @param target         目标状态；不可为 {@code null}
     * @param evidence       证据包；不可为 {@code null}
     * @param versionBinding 版本绑定；不可为 {@code null}
     * @throws IllegalStateException 任务表未接入、推进权不足、状态序列非法或版本不一致时抛出
     */
    public void advance(
            String taskId,
            LoopRole role,
            LoopState target,
            EvidenceBundle evidence,
            VersionBinding versionBinding) {
        orchestrator().advance(taskId, role, target, evidence, versionBinding);
    }

    /**
     * 对失败观察做分类。
     *
     * @param observation 失败观察；不可为 {@code null}
     * @return 失败分类
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public FailureCategory classify(FailureObservation observation) {
        return failureClassifier.classify(observation);
    }

    /**
     * 读取任务项的完整状态轨迹。
     *
     * @param taskId 任务项标识
     * @return 状态记录列表，按发生时间升序
     * @throws IllegalStateException 任务表未接入时抛出
     * @throws io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort.LoopTaskTableException
     *         读取失败时抛出
     */
    public List<LoopStateRecord> trajectory(String taskId) {
        return taskTableService().trajectory(taskId);
    }

    /**
     * 读取任务项的当前状态。
     *
     * @param taskId 任务项标识
     * @return 当前状态记录；无记录时返回 {@code null}
     * @throws IllegalStateException 任务表未接入时抛出
     * @throws io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort.LoopTaskTableException
     *         读取失败时抛出
     */
    public LoopStateRecord currentState(String taskId) {
        return taskTableService().currentState(taskId);
    }

    /**
     * 轮询待处理的任务项 —— 消息丢失后的恢复路径。
     *
     * @param state 状态；可为 {@code null} 表示不限
     * @param role  接手角色；可为 {@code null} 表示不限
     * @return 待处理的任务项标识列表
     * @throws IllegalStateException 任务表未接入时抛出
     * @throws io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort.LoopTaskTableException
     *         查询失败时抛出
     */
    public List<String> pollPending(LoopState state, LoopRole role) {
        return orchestrator().pollPending(state, role);
    }

    /**
     * 返回某状态该由哪条业务线接手。
     *
     * <p><b>为什么这条不依赖任务表</b>：
     * 业务线映射是<b>纯规则</b>，与部署配置无关 ——
     * 所以它在任何部署形态下都成立，包括任务表尚未接入时。
     *
     * @param state 状态；不可为 {@code null}
     * @return 接手的业务线
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopLine handoffLineFor(LoopState state) {
        return LoopOrchestrator.handoffLineOf(state);
    }

    /**
     * 构造当前生效的任务表服务。
     *
     * <p><b>为什么每次调用都重新构造</b>：
     * 任务表服务绑定了任务表端口实例，
     * 而端口实例在装配期才确定 —— 缓存它就等于缓存了一个可能过期的假设。
     * 服务本身是轻量包装，重建成本远低于「用错实例」的风险。
     *
     * @return 任务表服务
     * @throws IllegalStateException 任务表未接入时抛出
     */
    private LoopTaskTableService taskTableService() {
        LoopTaskTablePort table = taskTableRegistry.deploymentDefault().orElseThrow(
                () -> new IllegalStateException(
                        "闭环任务表端口未接入 —— 装配期校验未通过，闭环不能推进状态"));
        return new LoopTaskTableService(table);
    }

    /**
     * 构造当前生效的编排器。
     *
     * @return 编排器
     * @throws IllegalStateException 任务表未接入时抛出
     */
    private LoopOrchestrator orchestrator() {
        return new LoopOrchestrator(taskTableService());
    }
}
