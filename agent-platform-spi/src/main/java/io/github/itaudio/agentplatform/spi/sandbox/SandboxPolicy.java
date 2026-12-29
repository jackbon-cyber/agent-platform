package io.github.itaudio.agentplatform.spi.sandbox;

import java.util.List;
import java.util.Set;

/**
 * 沙箱策略 —— 平台侧的沙箱治理策略。
 *
 * <p><b>刻意不含 backend 字段</b>（R-T5-2 / 5.12）：
 * 后端由<b>部署配置</b>决定，SHALL NOT 硬编码进智能体定义或策略对象。
 * 若本 record 带 {@code backend} 字段，策略对象就成了后端标识的携带者，
 * 「定义与策略对象中均不出现具体后端标识」这条约束随之被破坏。
 *
 * <p>本 record 只表达<b>与执行环境无关</b>的治理意图：
 * 资源上限、镜像白名单、租约等待策略、产物投递目标。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param cpuLimit           CPU 上限（核）；不可为 {@code null}，须为正数
 * @param memoryLimitMb      内存上限（MB）；不可为 {@code null}，须为正数
 * @param ephemeralStorageMb 临时存储上限（MB）；不可为 {@code null}，须为正数
 * @param timeoutSeconds     执行超时（秒）；不可为 {@code null}，须为正数
 * @param idleTimeoutSeconds 空闲回收时长（秒）；不可为 {@code null}，须为非负数（0 表示不启用空闲回收）
 * @param isolation          隔离模式；不可为 {@code null}
 * @param imageWhitelist     允许使用的镜像白名单；不可为 {@code null}（空集表示不允许任何镜像）
 * @param leaseWaitPolicy    租约冲突时的等待策略；不可为 {@code null}
 * @param leaseWaitSeconds   租约等待时长（秒）；不可为 {@code null}，须为非负数
 * @param artifactTargets    产物投递目标；不可为 {@code null}（空集表示不投递）
 */
public record SandboxPolicy(
        double cpuLimit,
        int memoryLimitMb,
        int ephemeralStorageMb,
        int timeoutSeconds,
        int idleTimeoutSeconds,
        Isolation isolation,
        Set<String> imageWhitelist,
        LeaseWaitPolicy leaseWaitPolicy,
        int leaseWaitSeconds,
        Set<String> artifactTargets) {

    /**
     * 隔离模式 —— 沙箱实例之间的隔离强度。
     *
     * <p><b>与执行环境无关</b>：模式表达的是<b>平台治理意图</b>
     * （「同一会话的沙箱之间是否共享进程空间」），
     * 后端把它翻译成各自环境的具体手段
     * （进程级 / 容器级 / Pod 级）。
     */
    public enum Isolation {

        /** 进程级隔离 —— 同一虚机内以独立进程执行，隔离强度最低。 */
        PROCESS,

        /** 容器级隔离 —— 独立容器 / Pod 执行。 */
        CONTAINER,

        /** microVM 级隔离 —— 每用户一台独立轻量虚机（Firecracker）。 */
        MICROVM
    }

    /**
     * 租约冲突时的等待策略。
     *
     * <p>spec 要求「后到请求按配置等待或收到占用提示」，
     * 因此等待与立即返回占用两种行为都在契约内。
     */
    public enum LeaseWaitPolicy {

        /** 等待至租约可用（受等待时长上限约束）。 */
        WAIT,

        /** 不等待，立即返回占用状态。 */
        REJECT
    }

    /**
     * 规范化构造：校验资源上限均为正数、白名单与投递目标非空。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SandboxPolicy {
        if (cpuLimit <= 0.0d || Double.isNaN(cpuLimit)) {
            throw new IllegalArgumentException("CPU 上限必须为正数，实际取值: " + cpuLimit);
        }
        if (memoryLimitMb <= 0) {
            throw new IllegalArgumentException("内存上限必须为正整数（MB），实际取值: " + memoryLimitMb);
        }
        if (ephemeralStorageMb <= 0) {
            throw new IllegalArgumentException("临时存储上限必须为正整数（MB），实际取值: " + ephemeralStorageMb);
        }
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("执行超时必须为正整数（秒），实际取值: " + timeoutSeconds);
        }
        if (idleTimeoutSeconds < 0) {
            throw new IllegalArgumentException(
                    "空闲回收时长不能为负数（秒），实际取值: " + idleTimeoutSeconds);
        }
        if (isolation == null) {
            throw new IllegalArgumentException("隔离模式不能为空");
        }
        if (imageWhitelist == null) {
            throw new IllegalArgumentException("镜像白名单不能为空（不允许任何镜像时传空集合）");
        }
        if (leaseWaitPolicy == null) {
            throw new IllegalArgumentException("租约等待策略不能为空");
        }
        if (leaseWaitSeconds < 0) {
            throw new IllegalArgumentException("租约等待时长不能为负数（秒），实际取值: " + leaseWaitSeconds);
        }
        if (artifactTargets == null) {
            throw new IllegalArgumentException("产物投递目标不能为空（不投递时传空集合）");
        }
        imageWhitelist = Set.copyOf(imageWhitelist);
        artifactTargets = Set.copyOf(artifactTargets);
    }

    /**
     * 判断镜像是否在白名单内。
     *
     * <p><b>白名单语义</b>：仅当镜像<b>精确</b>命中白名单中的一项才允许使用。
     * 不做前缀匹配或通配 —— 否则「白名单」会退化成「名字里含有某段字符串即放行」，
     * 越权镜像可借前缀绕过。
     *
     * @param image 镜像标识；不可为 {@code null}
     * @return 在白名单内返回 {@code true}
     */
    public boolean imageAllowed(String image) {
        return image != null && imageWhitelist.contains(image);
    }

    /**
     * 返回允许使用的镜像清单。
     *
     * @return 不可变镜像清单
     */
    public List<String> allowedImages() {
        return List.copyOf(imageWhitelist);
    }
}
