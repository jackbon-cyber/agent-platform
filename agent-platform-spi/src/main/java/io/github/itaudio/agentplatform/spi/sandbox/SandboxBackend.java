package io.github.itaudio.agentplatform.spi.sandbox;

import java.util.List;

/**
 * 沙箱后端契约 —— 可替换的技术栈接口。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体执行环境 API 类型（容器编排 API、集群客户端、
 * 容器客户端、进程句柄等）。换执行环境只需换一个实现类，
 * 契约与调用方都不变。
 *
 * <p><b>平台策略不在本契约里（R-T5-3 同源原则）</b>：
 * 镜像白名单校验、租约与并发互斥、会话隔离、产物投递记录、回收清理
 * 都是<b>平台语义</b>，由 core 的能力实现；本契约只负责「把命令跑起来」
 * 与「把沙箱创建 / 销毁掉」。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface SandboxBackend {

    /**
     * 返回本后端的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义与 {@link SandboxPolicy} 中均不出现本标识。
     *
     * @return 后端标识；不可为空白
     */
    String id();

    /**
     * 判断本后端在当前环境是否可用。
     *
     * <p>spec 要求「配置指定了当前环境不存在的后端 → 装配期失败并指明后端不可用，
     * SHALL NOT 静默回退」。可用性判定因此必须<b>在装配期</b>发生。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 创建一个沙箱实例。
     *
     * <p>实现必须把 {@link SandboxPolicy} 中的资源上限
     * （CPU / 内存 / 临时存储 / 执行超时）真实落到执行环境上 ——
     * 契约参数必须真生效，否则平台侧的配额声明只是一句空话。
     *
     * @param key        隔离标识（含会话维度）；不可为 {@code null}
     * @param image      镜像标识；不可为空白
     * @param policy     资源与治理策略；不可为 {@code null}
     * @return 创建后的沙箱实例；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 创建失败时抛出
     */
    SandboxInstance create(SandboxIsolationKey key, String image, SandboxPolicy policy);

    /**
     * 在沙箱内执行一条命令。
     *
     * <p>实现必须：
     * <ul>
     *   <li>遵守 {@link SandboxPolicy#timeoutSeconds()} 的执行超时，
     *       超时则<b>终止</b>该次执行；</li>
     *   <li>遵守 {@link SandboxPolicy#leaseWaitPolicy()} ——
     *       租约被占用且策略为 {@link SandboxPolicy.LeaseWaitPolicy#REJECT} 时，
     *       立即返回占用状态而不执行。</li>
     * </ul>
     *
     * @param key     隔离标识（含会话维度）；不可为 {@code null}
     * @param command 命令行；不可为空白
     * @return 执行结果（含退出码、输出与是否超时）
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 执行失败时抛出
     */
    SandboxExecution execute(SandboxIsolationKey key, String command);

    /**
     * 保存当前沙箱的内存与磁盘快照并休眠 —— 后端特有动作。
     *
     * <p><b>为什么在契约里暴露这一动作</b>：常驻 Agent 的云端电脑
     * 需要「空闲时释放计算资源、保留工作现场」；
     * 快照保存后 VM 进程停止，磁盘与内存状态仍可按需恢复。
     *
     * <p>不支持快照的后端用 {@link #supportsSnapshot()} 如实声明 {@code false}，
     * 调用方不得假定本动作一定可用。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     * @throws SandboxBackendException 后端不支持快照或保存失败时抛出
     */
    default void suspend(SandboxIsolationKey key) {
        throw new SandboxBackendException(
                "后端 " + id() + " 不支持快照休眠: " + key.compositeId());
    }

    /**
     * 从最近一次快照恢复沙箱并唤醒 —— 后端特有动作。
     *
     * <p><b>恢复后工作现场不变</b>：快照之前写入的工作目录文件与执行状态
     * 在唤醒后仍可见，因此「重建计算环境」不会丢失任务进度。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     * @throws SandboxBackendException 后端不支持快照或恢复失败时抛出
     */
    default void resume(SandboxIsolationKey key) {
        throw new SandboxBackendException(
                "后端 " + id() + " 不支持快照唤醒: " + key.compositeId());
    }

    /**
     * 声明本后端是否真实支持快照休眠 / 唤醒。
     *
     * <p><b>为什么要显式声明</b>：调用方据此决定是否启用
     * {@code idleTimeoutSeconds} 的快照休眠策略；
     * 谎称支持会让空闲回收静默退化为「直接销毁」。
     *
     * @return 支持快照时返回 {@code true}
     */
    default boolean supportsSnapshot() {
        return false;
    }

    /**
     * 回收一个沙箱实例 —— 终止其中的一切并释放资源。
     *
     * <p>spec 要求「超时后该次执行被终止且沙箱资源被回收」，
     * 也要求「未投递的临时文件在沙箱回收时一并清理」。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 回收失败时抛出
     */
    void destroy(SandboxIsolationKey key);

    /**
     * 列出沙箱内当前存在的文件路径。
     *
     * <p>供平台侧识别「已投递」与「未投递」的产物 ——
     * 未投递的文件在回收时必须被清理。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     * @return 文件路径列表；沙箱不存在时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 列举失败时抛出
     */
    List<String> listFiles(SandboxIsolationKey key);

    /**
     * 读取沙箱内某个文件的字节内容。
     *
     * @param key         隔离标识（含会话维度）；不可为 {@code null}
     * @param filePath    文件路径；不可为空白
     * @return 文件内容
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 读取失败时抛出（含文件不存在）
     */
    byte[] readFile(SandboxIsolationKey key, String filePath);

    /**
     * 把沙箱内的文件写入某个投递目标。
     *
     * <p>「投递目标」是<b>平台侧</b>的抽象（路径或外部位置标识），
     * 不是某个具体存储系统的客户端类型 ——
     * 后端只负责把字节搬到目标位置。
     *
     * @param key      隔离标识（含会话维度）；不可为 {@code null}
     * @param filePath 文件路径；不可为空白
     * @param target   投递目标；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SandboxBackendException 投递失败时抛出
     */
    void deliverArtifact(SandboxIsolationKey key, String filePath, String target);

    /**
     * 沙箱后端的失败异常。
     *
     * <p>只携带字符串信息，零技术栈类型。
     */
    class SandboxBackendException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public SandboxBackendException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SandboxBackendException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
