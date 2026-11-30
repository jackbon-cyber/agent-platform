package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Git 平台注册表 —— 平台侧的<b>Git 平台选择</b>逻辑。
 *
 * <p><b>为什么需要它</b>：
 * {@code loop.git.platform} 端口的实现（Gitea / GitLab / 降级）
 * 在端口层被解析出来，
 * 而修复线与发现线需要知道「当前部署生效的那个 Git 平台是哪一个」。
 * 两者的契约一致（实现本身就是 {@link GitPlatformPort}），
 * 但实例要在装配期对号入座 —— 本注册表就是那个对号入座的地方。
 *
 * <p><b>与端口注册表的分工</b>：
 * 端口注册表回答「有哪些实现<b>可选</b>」，
 * 本注册表回答「当前部署<b>选中</b>了哪一个」。前者是候选集，后者是单选结果。
 *
 * <p><b>降级必须显式可见</b>：
 * Git 平台的降级实现只把动作记录到本地，不真正执行 ——
 * 「提单成功但其实什么都没发生」是最危险的一类静默降级，
 * 因此降级标记与原因一并保留，供运行期查询。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link GitPlatformPort} 契约。
 */
public final class LoopGitPlatformRegistry {

    /** 实现标识 → Git 平台实现。 */
    private final Map<String, GitPlatformPort> platforms = new LinkedHashMap<>();

    /** 部署级默认 Git 平台 —— 由端口绑定阶段写入。 */
    private volatile GitPlatformPort deploymentDefault;

    /** 部署级默认 Git 平台的实现标识 —— 与部署级默认 Git 平台同时写入。 */
    private volatile String deploymentDefaultImplementationId;

    /** 部署级默认 Git 平台是否为降级实现。 */
    private volatile boolean deploymentDefaultDegraded;

    /** 部署级默认 Git 平台的降级原因。 */
    private volatile String deploymentDefaultDegradationReason;

    /**
     * 登记<b>部署级默认 Git 平台</b> —— 端口绑定阶段写入。
     *
     * @param implementationId 实现标识；不可为空白
     * @param platform         Git 平台实现；不可为 {@code null}
     * @param degraded         被登记的是否为降级实现
     * @param degradationReason 降级原因；未降级时可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopGitPlatformRegistry registerDeploymentDefault(
            String implementationId,
            GitPlatformPort platform,
            boolean degraded,
            String degradationReason) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("部署级默认 Git 平台的实现标识不能为空");
        }
        if (platform == null) {
            throw new IllegalArgumentException("部署级默认 Git 平台不能为空");
        }
        this.deploymentDefault = platform;
        this.deploymentDefaultImplementationId = implementationId.trim();
        this.deploymentDefaultDegraded = degraded;
        this.deploymentDefaultDegradationReason =
                degraded ? (degradationReason == null ? "降级实现" : degradationReason) : null;
        return this;
    }

    /**
     * 返回部署级默认 Git 平台的实现标识。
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
     * 返回部署级默认 Git 平台。
     *
     * @return 部署级默认 Git 平台；未接入端口绑定时返回空
     */
    public Optional<GitPlatformPort> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 返回部署级默认 Git 平台的降级事实。
     *
     * @return 降级返回 {@code true}；未接入端口绑定时返回 {@code false}
     */
    public boolean deploymentDefaultDegraded() {
        return deploymentDefaultDegraded;
    }

    /**
     * 返回部署级默认 Git 平台的降级原因。
     *
     * @return 降级原因；未降级或未接入端口绑定时返回 {@code null}
     */
    public Optional<String> deploymentDefaultDegradationReason() {
        return Optional.ofNullable(deploymentDefaultDegradationReason);
    }

    /**
     * 登记一条 Git 平台实现。
     *
     * @param implementationId 实现标识；不可为空白
     * @param platform          Git 平台实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopGitPlatformRegistry register(String implementationId, GitPlatformPort platform) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("Git 平台实现标识不能为空");
        }
        if (platform == null) {
            throw new IllegalArgumentException("Git 平台实现不能为空");
        }
        platforms.put(implementationId.trim(), platform);
        return this;
    }

    /**
     * 解析指定标识的 Git 平台。
     *
     * <p><b>不可用即失败，不静默回退</b>：
     * 找不到时抛异常并列出已注册的标识 ——
     * 静默回退会让「配置选了 Gitea，实际提单提到了别处」
     * 这类问题彻底无从察觉。
     *
     * @param implementationId 实现标识；不可为空白
     * @return Git 平台实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 该实现未注册时抛出
     */
    public GitPlatformPort resolve(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("Git 平台实现标识不能为空");
        }
        GitPlatformPort platform = platforms.get(implementationId.trim());
        if (platform == null) {
            throw new IllegalStateException(
                    "配置的 Git 平台实现在当前环境不可用: " + implementationId
                            + "，已注册的可用实现: " + platforms.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return platform;
    }

    /**
     * 查找指定标识的 Git 平台，不抛异常。
     *
     * @param implementationId 实现标识；不可为空白
     * @return Git 平台实现；未注册时返回空
     */
    public Optional<GitPlatformPort> find(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(platforms.get(implementationId.trim()));
    }

    /**
     * 返回全部已注册的实现标识。
     *
     * @return 实现标识集合
     */
    public java.util.Set<String> registeredImplementationIds() {
        return java.util.Set.copyOf(platforms.keySet());
    }
}
