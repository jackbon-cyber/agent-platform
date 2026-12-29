package io.github.itaudio.agentplatform.core.capability.sandbox;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.sandbox.ArtifactDelivery;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 沙箱能力（{@code sandbox}）—— 平台侧的沙箱治理。
 *
 * <p><b>平台策略与技术栈执行分离（R-T5-3 同源原则）</b>：
 * 本能力负责<b>平台语义</b>—— 镜像白名单管控、租约与并发互斥、
 * 会话隔离、产物投递记录、回收清理；
 * 「把命令跑起来」由注入的 {@link SandboxBackend} 负责。
 * 换后端（容器化 ↔ 编排集群）只换实现类，本能力与智能体定义均不变。
 *
 * <p><b>后端不在策略里（R-T5-2）</b>：{@link SandboxPolicy} 刻意不含
 * {@code backend} 字段 —— 后端由<b>部署配置</b>决定，
 * 智能体定义与策略对象中均不出现具体后端标识。
 *
 * <p><b>能力自身是入口，不是转发器</b>（Task 4 的教训）：
 * 调用方经本能力的 {@link #createSandbox} / {@link #execute} /
 * {@link #deliverArtifacts} / {@link #reclaim} 操作沙箱。
 *
 * <p><b>会话隔离是结构性的</b>：沙箱实例按
 * {@link SandboxIsolationKey}（含会话维度）登记在案，
 * 跨会话访问<b>在查到实例之前</b>即被拒绝 ——
 * 不是「读到了但拒绝」，而是根本读不到。
 *
 * <p><b>租约与并发互斥</b>：同一沙箱在任一时刻至多被一个执行占用。
 * 后到请求按 {@link SandboxPolicy.LeaseWaitPolicy} 等待或收到占用提示，
 * SHALL NOT 并发操作同一沙箱实例。
 *
 * <p><b>未声明即不可用</b>：能力实现可能已注册但当前定义未声明它，
 * 此时所有沙箱入口抛 {@link IllegalStateException}。
 */
public final class SandboxCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "sandbox";

    /** 配置键：执行超时（秒）。 */
    public static final String CONFIG_TIMEOUT_SECONDS = "timeoutSeconds";

    /** 配置键：空闲超时（秒）。 */
    public static final String CONFIG_IDLE_TIMEOUT_SECONDS = "idleTimeoutSeconds";

    /** 配置键：镜像白名单。 */
    public static final String CONFIG_IMAGE_WHITELIST = "imageWhitelist";

    /** 配置键：隔离模式。 */
    public static final String CONFIG_ISOLATION = "isolation";

    /** 配置键：CPU 上限（核）。 */
    public static final String CONFIG_CPU_LIMIT = "cpuLimit";

    /** 配置键：内存上限（MB）。 */
    public static final String CONFIG_MEMORY_LIMIT_MB = "memoryLimitMb";

    /** 配置键：临时存储上限（MB）。 */
    public static final String CONFIG_EPHEMERAL_STORAGE_MB = "ephemeralStorageMb";

    /** 配置键：租约等待策略。 */
    public static final String CONFIG_LEASE_WAIT_POLICY = "leaseWaitPolicy";

    /** 配置键：租约等待时长（秒）。 */
    public static final String CONFIG_LEASE_WAIT_SECONDS = "leaseWaitSeconds";

    /** 配置键：产物投递目标。 */
    public static final String CONFIG_ARTIFACT_TARGETS = "artifactTargets";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code sandbox} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_TIMEOUT_SECONDS,
            CONFIG_IDLE_TIMEOUT_SECONDS,
            CONFIG_IMAGE_WHITELIST,
            CONFIG_ISOLATION,
            CONFIG_CPU_LIMIT,
            CONFIG_MEMORY_LIMIT_MB,
            CONFIG_EPHEMERAL_STORAGE_MB,
            CONFIG_LEASE_WAIT_POLICY,
            CONFIG_LEASE_WAIT_SECONDS,
            CONFIG_ARTIFACT_TARGETS);

    /** 默认 CPU 上限。 */
    public static final double DEFAULT_CPU_LIMIT = 1.0d;

    /** 默认内存上限（MB）。 */
    public static final int DEFAULT_MEMORY_LIMIT_MB = 512;

    /** 默认临时存储上限（MB）。 */
    public static final int DEFAULT_EPHEMERAL_STORAGE_MB = 1024;

    /** 默认执行超时（秒）。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 60;

    /** 默认空闲回收时长（秒）—— 0 表示不启用空闲回收。 */
    public static final int DEFAULT_IDLE_TIMEOUT_SECONDS = 0;

    /** 默认租约等待时长（秒）。 */
    public static final int DEFAULT_LEASE_WAIT_SECONDS = 5;

    /** 沙箱后端 —— 本能力独占。 */
    private final SandboxBackend backend;

    /** 时钟 —— 产物投递记录的时间来源。 */
    private final Clock clock;

    /**
     * 本次装配是否声明并装配了本能力。
     *
     * <p>能力实例长期存活，未声明时必须<b>结构上</b>不可用。
     */
    private volatile boolean assembled;

    /** 生效的沙箱策略；装配期按配置刷新。 */
    private volatile SandboxPolicy policy;

    /**
     * 隔离标识 → 沙箱实例。
     *
     * <p><b>会话隔离的结构性来源</b>：键含会话维度，
     * 跨会话访问根本查不到实例。
     */
    private final Map<SandboxIsolationKey, SandboxInstance> instances = new ConcurrentHashMap<>();

    /**
     * 隔离标识 → 租约持有者标识（当前占用者）。
     *
     * <p>值为持有者的<b>唯一标识</b>（例如执行请求标识）；
     * 值为 {@code null} 表示无占用。租约的获取与释放在
     * {@link #acquireLease} / {@link #releaseLease} 中以
     * {@code compute} 原子完成 —— 同一沙箱不会被两个执行同时持有。
     */
    private final Map<SandboxIsolationKey, String> leases = new ConcurrentHashMap<>();

    /** 休眠时保存的快照元数据 —— 键含会话与沙箱维度，不落在 VM 内。 */
    private final Map<SandboxIsolationKey, String> snapshots = new ConcurrentHashMap<>();

    /** 已投递的产物记录 —— 供审计与追溯。 */
    private final List<ArtifactDelivery> artifactDeliveries = new ArrayList<>();

    /**
     * 隔离标识 → 最近一次活动时间。
     *
     * <p><b>用于空闲回收</b>：{@code idleTimeoutSeconds} 生效时，
     * 超过该时长未被使用的沙箱实例被自动回收（释放后端资源）。
     * 值为 {@code null} 表示该实例从未被使用（创建即为活动时刻）。
     */
    private final Map<SandboxIsolationKey, Instant> lastActivity = new ConcurrentHashMap<>();

    /**
     * 以给定后端创建。
     *
     * @param backend 沙箱后端；不可为 {@code null}
     * @throws IllegalArgumentException 后端为 {@code null} 时抛出
     */
    public SandboxCapability(SandboxBackend backend) {
        this(backend, Clock.systemUTC());
    }

    /**
     * 以给定后端与时钟创建。
     *
     * @param backend 沙箱后端；不可为 {@code null}
     * @param clock   时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public SandboxCapability(SandboxBackend backend, Clock clock) {
        if (backend == null) {
            throw new IllegalArgumentException("沙箱后端不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.backend = backend;
        this.clock = clock;
        this.policy = defaultPolicy();
    }

    // ---- 能力入口 -------------------------------------------------------------------

    /**
     * 创建一个沙箱实例。
     *
     * <p><b>镜像白名单先行</b>：白名单外的镜像<b>直接拒绝</b>，
     * 且<b>不创建任何实例</b> —— 白名单校验在调用后端之前完成。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @param image     镜像标识；不可为空白
     * @return 创建后的沙箱实例
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 镜像不在白名单内时抛出（并指明该镜像不被允许）
     * @throws SandboxBackend.SandboxBackendException 后端创建失败时抛出
     */
    public SandboxInstance createSandbox(String sessionId, String sandboxId, String image) {
        requireAssembled();
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("镜像标识不能为空");
        }
        SandboxPolicy currentPolicy = policy;
        if (!currentPolicy.imageAllowed(image)) {
            // 拒绝且不创建任何实例 —— 校验在调用后端之前完成。
            throw new IllegalArgumentException(
                    "镜像不在允许的白名单内，拒绝创建沙箱: " + image
                            + "，允许的镜像: " + currentPolicy.allowedImages());
        }
        SandboxIsolationKey key = new SandboxIsolationKey(sessionId, sandboxId);
        SandboxInstance instance = backend.create(key, image, currentPolicy);
        instances.put(key, instance);
        lastActivity.put(key, Instant.now(clock));
        return instance;
    }

    /**
     * 回收空闲超时的沙箱实例。
     *
     * <p><b>{@code idleTimeoutSeconds} 的行为效果</b>：配置了空闲回收时长后，
     * 超过该时长未被使用的沙箱实例被回收 ——
     * 后端资源被释放，未投递的临时文件随之清理。
     * 未配置（0）时本方法不做任何事。
     *
     * <p><b>为什么需要显式调用</b>：平台的回收时机由调用方决定
     * （会话结束、轮转调度等），本能力不自带后台线程 ——
     * 后台线程会让「能力未声明即无行为」这条保证变得难以断言。
     * 调用方经本入口触发，得到确定的、可断言的行为。
     *
     * @return 本次被回收的沙箱数量
     */
    public int reclaimIdleSandboxes() {
        requireAssembled();
        int idleTimeoutSeconds = policy.idleTimeoutSeconds();
        if (idleTimeoutSeconds <= 0) {
            // 未启用空闲回收 —— 不做任何事。
            return 0;
        }
        Instant now = Instant.now(clock);
        Instant threshold = now.minusSeconds(idleTimeoutSeconds);
        List<SandboxIsolationKey> expired = new ArrayList<>();
        for (Map.Entry<SandboxIsolationKey, Instant> entry : lastActivity.entrySet()) {
            if (entry.getValue().isBefore(threshold)) {
                expired.add(entry.getKey());
            }
        }
        int reclaimed = 0;
        for (SandboxIsolationKey key : expired) {
            // 正被占用的实例不回收 —— 回收会让在跑的执行失去沙箱。
            if (leases.get(key) != null) {
                continue;
            }
            try {
                if (backend.supportsSnapshot()) {
                    // 支持快照的后端（如 microVM）：保存内存与磁盘现场并休眠，
                    // 不销毁实例 —— 唤醒后继续原有工作区。
                    backend.suspend(key);
                    snapshots.put(key, key.compositeId());
                } else {
                    // 不支持快照的后端：按既有语义回收实例与临时文件，
                    // 不留「休眠」的假象。
                    reclaim(key);
                }
                reclaimed++;
            } catch (RuntimeException failure) {
                // 回收 / 休眠失败不影响其余实例 —— 失败留待下次扫描重试。
                continue;
            }
        }
        return reclaimed;
    }

    /**
     * 按需唤醒已快照休眠的沙箱 —— 不重建工作现场。
     *
     * <p><b>为什么与 {@link #createSandbox} 分开</b>：
     * 唤醒从快照恢复内存与磁盘状态，实例与会话归属保持不变；
     * 若没有快照，则调用方应走 {@link #createSandbox} 重新创建。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @return 唤醒后的沙箱实例；不存在快照时抛 {@link IllegalStateException}
     * @throws IllegalStateException 本能力未装配或该实例未处于快照休眠状态时抛出
     */
    public SandboxInstance resumeSandbox(String sessionId, String sandboxId) {
        requireAssembled();
        SandboxIsolationKey key = resolveOwnedKey(sessionId, sandboxId);
        if (!snapshots.containsKey(key)) {
            throw new IllegalStateException(
                    "沙箱 " + key.compositeId() + " 未处于快照休眠状态，无法唤醒");
        }
        backend.resume(key);
        snapshots.remove(key);
        touch(key);
        return instances.get(key);
    }

    /**
     * 返回当前处于快照休眠状态的隔离标识。
     *
     * @return 休眠实例集合的不可变副本
     */
    public Set<SandboxIsolationKey> suspendedSandboxes() {
        return Set.copyOf(snapshots.keySet());
    }

    /**
     * 记录一次活动 —— 刷新实例的空闲计时。
     *
     * @param key 隔离标识
     */
    private void touch(SandboxIsolationKey key) {
        lastActivity.put(key, Instant.now(clock));
    }

    /**
     * 在沙箱内执行一条命令。
     *
     * <p><b>租约与并发互斥</b>：执行前必须先获取租约；
     * 同一沙箱在任一时刻至多被一个执行占用。
     * 后到请求按 {@link SandboxPolicy.LeaseWaitPolicy}
     * 等待至多 {@code leaseWaitSeconds}，或立即收到占用提示。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @param command   命令行；不可为空白
     * @param holderId  执行请求的唯一标识；不可为空白
     * @return 执行结果；因租约占用而未执行时返回占用状态（退出码非零且输出指明占用）
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 跨会话访问时抛出
     * @throws SandboxBackend.SandboxBackendException 后端执行失败时抛出
     */
    public SandboxExecution execute(
            String sessionId, String sandboxId, String command, String holderId) {
        requireAssembled();
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        if (holderId == null || holderId.isBlank()) {
            throw new IllegalArgumentException("执行请求标识不能为空");
        }
        SandboxIsolationKey key = resolveOwnedKey(sessionId, sandboxId);
        if (snapshots.containsKey(key)) {
            // 休眠中的沙箱必须先唤醒再执行 —— 否则命令会落到一个已停止的 VM 上。
            resumeSandbox(sessionId, sandboxId);
        }
        touch(key);

        if (!acquireLease(key, holderId)) {
            // 后到请求按配置收到占用提示，而非并发操作同一实例。
            return new SandboxExecution(
                    75, "沙箱 " + key.compositeId() + " 已被占用，本次请求未执行", false);
        }
        try {
            SandboxExecution execution = backend.execute(key, command);
            if (execution.timedOut()) {
                // 超时 → 执行被终止且沙箱资源被回收。
                reclaim(key);
            }
            return execution;
        } finally {
            releaseLease(key, holderId);
        }
    }

    /**
     * 把沙箱内的文件作为产物投递到指定目标。
     *
     * <p>投递记录含<b>来源会话</b>与<b>来源沙箱</b>。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @param filePath  文件路径；不可为空白
     * @param target    投递目标；不可为空白
     * @return 产物投递记录
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 跨会话访问时抛出
     * @throws SandboxBackend.SandboxBackendException 后端投递失败时抛出
     */
    public ArtifactDelivery deliverArtifact(
            String sessionId, String sandboxId, String filePath, String target) {
        requireAssembled();
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("投递目标不能为空");
        }
        SandboxIsolationKey key = resolveOwnedKey(sessionId, sandboxId);
        touch(key);
        // 投递目标必须在声明的清单内 —— 未声明的目标一律拒绝。
        requireDeclaredArtifactTarget(target);
        backend.deliverArtifact(key, filePath, target);
        ArtifactDelivery delivery = new ArtifactDelivery(
                "artifact-" + key.compositeId() + "-" + filePath,
                key,
                filePath,
                target,
                Instant.now(clock));
        synchronized (artifactDeliveries) {
            artifactDeliveries.add(delivery);
        }
        return delivery;
    }

    /**
     * 校验产物投递目标是否在声明的清单内。
     *
     * <p><b>为什么是硬拒绝</b>：{@code artifactTargets} 是<b>声明的投递目标清单</b>。
     * 若它被读进策略却不约束行为，用户写下的清单就成了摆设 ——
     * 向任何目标投递都能成功，清单形同虚设。
     * 因此：未声明的目标 → 拒绝并给出可定位错误（指明该目标与允许的清单）。
     *
     * <p><b>空清单的语义</b>：未配置 {@code artifactTargets} 时清单为空 ——
     * 此时**任何**投递都被拒绝。这是有意的保守默认：
     * 「没声明就不许投」比「没声明就全都能投」更安全，
     * 也与镜像白名单「不在白名单内即拒绝」的语义一致。
     *
     * @param target 投递目标；不可为空白
     * @throws IllegalArgumentException 目标未在声明清单内时抛出
     */
    private void requireDeclaredArtifactTarget(String target) {
        Set<String> declared = policy.artifactTargets();
        if (declared.contains(target)) {
            return;
        }
        throw new IllegalArgumentException(
                "产物投递目标不在声明的清单内，拒绝投递: " + target
                        + "，已声明的投递目标: " + declared);
    }

    /**
     * 投递沙箱内的<b>全部</b>文件到指定目标。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @param target    投递目标；不可为空白
     * @return 产物投递记录列表
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 跨会话访问时抛出
     * @throws SandboxBackend.SandboxBackendException 后端投递失败时抛出
     */
    public List<ArtifactDelivery> deliverArtifacts(
            String sessionId, String sandboxId, String target) {
        requireAssembled();
        SandboxIsolationKey key = resolveOwnedKey(sessionId, sandboxId);
        List<String> files = backend.listFiles(key);
        List<ArtifactDelivery> deliveries = new ArrayList<>();
        for (String file : files) {
            deliveries.add(deliverArtifact(sessionId, sandboxId, file, target));
        }
        return List.copyOf(deliveries);
    }

    /**
     * 回收沙箱 —— 终止其中的一切、释放资源，并清理未投递的临时文件。
     *
     * @param sessionId 会话标识；不可为空白
     * @param sandboxId 沙箱标识；不可为空白
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 跨会话访问时抛出
     * @throws SandboxBackend.SandboxBackendException 后端回收失败时抛出
     */
    public void reclaim(String sessionId, String sandboxId) {
        requireAssembled();
        SandboxIsolationKey key = resolveOwnedKey(sessionId, sandboxId);
        reclaim(key);
    }

    /**
     * 返回已投递的产物记录。
     *
     * @return 产物投递记录的不可变副本
     */
    public List<ArtifactDelivery> artifactDeliveries() {
        synchronized (artifactDeliveries) {
            return List.copyOf(artifactDeliveries);
        }
    }

    /**
     * 返回当前生效的沙箱策略。
     *
     * @return 沙箱策略
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public SandboxPolicy policy() {
        requireAssembled();
        return policy;
    }

    /**
     * 返回本能力持有的沙箱后端。
     *
     * @return 沙箱后端
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public SandboxBackend backend() {
        requireAssembled();
        return backend;
    }

    // ---- 能力契约 -------------------------------------------------------------------

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void onAssemblyStart() {
        this.assembled = false;
    }

    @Override
    public void validate(CapabilityContext context) {
        // 后端不可用 → 装配期失败并指明后端不可用，SHALL NOT 静默回退。
        if (!backend.available()) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的沙箱后端在当前环境不可用: "
                            + backend.id() + "（装配失败，不做静默回退）");
        }
        Integer timeoutSeconds =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TIMEOUT_SECONDS);
        if (timeoutSeconds != null && timeoutSeconds <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_TIMEOUT_SECONDS + " 必须为正整数");
        }
        Double cpuLimit = CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_CPU_LIMIT);
        if (cpuLimit != null && (cpuLimit <= 0.0d || Double.isNaN(cpuLimit))) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_CPU_LIMIT + " 必须为正数");
        }
        Integer memoryLimitMb =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MEMORY_LIMIT_MB);
        if (memoryLimitMb != null && memoryLimitMb <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MEMORY_LIMIT_MB + " 必须为正整数");
        }
        Integer ephemeralStorageMb =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_EPHEMERAL_STORAGE_MB);
        if (ephemeralStorageMb != null && ephemeralStorageMb <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EPHEMERAL_STORAGE_MB + " 必须为正整数");
        }
        Integer leaseWaitSeconds =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_LEASE_WAIT_SECONDS);
        if (leaseWaitSeconds != null && leaseWaitSeconds < 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_LEASE_WAIT_SECONDS + " 不能为负数");
        }
        String leaseWaitPolicy = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_LEASE_WAIT_POLICY, null);
        if (leaseWaitPolicy != null
                && !Set.of("WAIT", "REJECT").contains(leaseWaitPolicy)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_LEASE_WAIT_POLICY
                            + " 只支持 [WAIT, REJECT]，收到: " + leaseWaitPolicy);
        }
        Integer idleTimeoutSeconds =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_IDLE_TIMEOUT_SECONDS);
        if (idleTimeoutSeconds != null && idleTimeoutSeconds < 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_IDLE_TIMEOUT_SECONDS + " 不能为负数");
        }
        String isolation = CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_ISOLATION, null);
        if (isolation != null && !Set.of("PROCESS", "CONTAINER", "MICROVM").contains(isolation)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_ISOLATION
                            + " 只支持 [PROCESS, CONTAINER, MICROVM]，收到: " + isolation);
        }
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        this.policy = buildPolicy(context);
        this.assembled = true;
    }

    // ---- 内部实现 -------------------------------------------------------------------

    /**
     * 从定义配置构造沙箱策略。
     *
     * <p><b>策略不含后端字段</b> —— 后端由部署配置决定。
     *
     * @param context 能力执行上下文
     * @return 沙箱策略
     */
    private SandboxPolicy buildPolicy(CapabilityContext context) {
        int timeoutSeconds = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_TIMEOUT_SECONDS, DEFAULT_TIMEOUT_SECONDS);
        double cpuLimit = CapabilityConfigs.optionalDoubleValue(
                context, CAPABILITY_ID, CONFIG_CPU_LIMIT) == null
                ? DEFAULT_CPU_LIMIT
                : CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_CPU_LIMIT);
        int memoryLimitMb = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_MEMORY_LIMIT_MB, DEFAULT_MEMORY_LIMIT_MB);
        int ephemeralStorageMb = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_EPHEMERAL_STORAGE_MB, DEFAULT_EPHEMERAL_STORAGE_MB);
        int leaseWaitSeconds = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_LEASE_WAIT_SECONDS, DEFAULT_LEASE_WAIT_SECONDS);
        String leaseWaitPolicyName = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_LEASE_WAIT_POLICY, "WAIT");
        // 空闲回收时长 —— 0 表示不启用空闲回收。
        int idleTimeoutSeconds = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_IDLE_TIMEOUT_SECONDS, DEFAULT_IDLE_TIMEOUT_SECONDS);
        // 隔离模式 —— 平台治理意图，由后端翻译成各自环境的手段。
        SandboxPolicy.Isolation isolation = SandboxPolicy.Isolation.valueOf(
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_ISOLATION, "CONTAINER"));
        Set<String> imageWhitelist = readStringSet(context, CONFIG_IMAGE_WHITELIST);
        Set<String> artifactTargets = readStringSet(context, CONFIG_ARTIFACT_TARGETS);
        return new SandboxPolicy(
                cpuLimit,
                memoryLimitMb,
                ephemeralStorageMb,
                timeoutSeconds,
                idleTimeoutSeconds,
                isolation,
                imageWhitelist,
                SandboxPolicy.LeaseWaitPolicy.valueOf(leaseWaitPolicyName),
                leaseWaitSeconds,
                artifactTargets);
    }

    /**
     * 构造默认策略 —— 装配前与未配置时使用。
     *
     * @return 默认沙箱策略
     */
    private static SandboxPolicy defaultPolicy() {
        return new SandboxPolicy(
                DEFAULT_CPU_LIMIT,
                DEFAULT_MEMORY_LIMIT_MB,
                DEFAULT_EPHEMERAL_STORAGE_MB,
                DEFAULT_TIMEOUT_SECONDS,
                DEFAULT_IDLE_TIMEOUT_SECONDS,
                SandboxPolicy.Isolation.CONTAINER,
                Set.of(),
                SandboxPolicy.LeaseWaitPolicy.WAIT,
                DEFAULT_LEASE_WAIT_SECONDS,
                Set.of());
    }

    /**
     * 从配置读取一个字符串集合。
     *
     * @param context 能力执行上下文
     * @param key     配置键
     * @return 字符串集合；未配置时返回空集合
     */
    private static Set<String> readStringSet(CapabilityContext context, String key) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID).get(key);
        if (!(configured instanceof List<?> values)) {
            return Set.of();
        }
        Set<String> result = new java.util.LinkedHashSet<>();
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty()) {
                result.add(text);
            }
        }
        return Set.copyOf(result);
    }

    /**
     * 解析并校验隔离标识 —— <b>跨会话访问在此被拒绝</b>。
     *
     * <p>拒绝发生在<b>查到实例之前</b>：别的会话的沙箱根本不在本会话的可见范围，
     * 因此连「实例存在」这一事实都不会泄露。
     *
     * @param sessionId 会话标识
     * @param sandboxId 沙箱标识
     * @return 隔离标识
     * @throws IllegalArgumentException 实例不存在或不属于该会话时抛出
     */
    private SandboxIsolationKey resolveOwnedKey(String sessionId, String sandboxId) {
        SandboxIsolationKey key = new SandboxIsolationKey(sessionId, sandboxId);
        if (!instances.containsKey(key)) {
            // 该会话下不存在此沙箱 —— 跨会话访问与访问不存在的沙箱在这里是同一件事。
            throw new IllegalArgumentException(
                    "沙箱 " + key.compositeId() + " 不存在或不属于当前会话，拒绝访问");
        }
        return key;
    }

    /**
     * 获取租约。
     *
     * <p><b>并发互斥</b>：{@code compute} 是原子的 ——
     * 同一沙箱在任一时刻至多被一个执行持有。
     *
     * @param key      隔离标识
     * @param holderId 持有者标识
     * @return 获取成功返回 {@code true}；被占用且等待超时返回 {@code false}
     */
    private boolean acquireLease(SandboxIsolationKey key, String holderId) {
        SandboxPolicy currentPolicy = policy;
        long deadline = System.nanoTime()
                + currentPolicy.leaseWaitSeconds() * 1_000_000_000L;
        while (true) {
            boolean[] acquired = new boolean[1];
            leases.compute(key, (ignored, currentHolder) -> {
                if (currentHolder == null || currentHolder.equals(holderId)) {
                    acquired[0] = true;
                    return holderId;
                }
                return currentHolder;
            });
            if (acquired[0]) {
                return true;
            }
            // 租约被占用：按配置等待或立即返回占用提示。
            if (currentPolicy.leaseWaitPolicy() == SandboxPolicy.LeaseWaitPolicy.REJECT) {
                return false;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * 释放租约。
     *
     * @param key      隔离标识
     * @param holderId 持有者标识
     */
    private void releaseLease(SandboxIsolationKey key, String holderId) {
        leases.computeIfPresent(key, (ignored, currentHolder) ->
                currentHolder.equals(holderId) ? null : currentHolder);
    }

    /**
     * 回收沙箱 —— 终止、释放资源并清理未投递的临时文件。
     *
     * @param key 隔离标识
     */
    private void reclaim(SandboxIsolationKey key) {
        backend.destroy(key);
        instances.remove(key);
        leases.remove(key);
        lastActivity.remove(key);
        snapshots.remove(key);
    }

    /**
     * 断言本能力已被装配（定义声明了它）。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，不得产生任何沙箱行为");
        }
    }

    /**
     * 返回本能力是否已被装配。
     *
     * @return 已装配返回 {@code true}
     */
    public boolean assembled() {
        return assembled;
    }

    /**
     * 返回当前登记的沙箱实例（按隔离标识）。
     *
     * @return 隔离标识 → 实例的映射副本
     */
    public Map<SandboxIsolationKey, SandboxInstance> instances() {
        return new LinkedHashMap<>(instances);
    }
}
