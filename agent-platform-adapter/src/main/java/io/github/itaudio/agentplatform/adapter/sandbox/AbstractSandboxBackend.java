package io.github.itaudio.agentplatform.adapter.sandbox;

import io.github.itaudio.agentplatform.adapter.sandbox.file.SandboxFileAccess;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 沙箱后端的公共骨架 —— 把<b>与执行环境无关</b>的共性行为收敛到一处。
 *
 * <p><b>为什么要有这一层</b>（Minor 7 的根因）：
 * 上一轮审查发现两个内置后端（容器化 / 编排集群）的
 * {@code listFiles} / {@code readFile} / {@code deliverArtifact} /
 * {@code policyOf} / {@code execute} 等方法<b>近乎逐字重复</b>。
 * 重复本身不是缺陷，<b>缺陷是重复带来的分叉无人发现</b>：
 * 两个后端各自演化，语义一旦分叉就没有任何机制能发现。
 * 上一轮 Critical 2 正是这样发生的 ——
 * 集群后端读宿主目录导致产物投递<b>静默失效</b>，
 * 而容器后端因绑定挂载<b>恰好可用</b>，把这个分叉彻底掩盖住了。
 *
 * <p><b>因此本类确立一条硬规矩</b>：
 * <b>凡是两个后端都必须一致的行为，一律写在这里，不允许子类覆写</b>。
 * 共性包括：
 * <ul>
 *   <li><b>参数校验</b>（隔离标识 / 镜像 / 命令 / 文件路径 / 投递目标）；</li>
 *   <li><b>策略登记与查找</b>（创建时登记、回收时注销、执行时取超时上限）；</li>
 *   <li><b>路径逃逸防护</b>（{@link #guardInsideWorkspace}）——
 *       这是<b>安全边界</b>，两个后端必须逐字同规则，
 *       否则就会出现「容器后端拦住 {@code ../}、集群后端没拦住」这类新分叉；</li>
 *   <li><b>文件操作的转发</b>（统一经 {@link SandboxFileAccess}，
 *       不直接碰宿主 {@code java.nio.file}）。</li>
 * </ul>
 *
 * <p><b>子类只需实现四组后端特有动作</b>：
 * <ol>
 *   <li><b>创建</b> —— {@link #createBackend}；</li>
 *   <li><b>执行</b> —— {@link #executeInBackend}；</li>
 *   <li><b>销毁</b> —— {@link #destroyBackend}；</li>
 *   <li><b>文件访问</b> —— {@link #fileAccess()}。</li>
 * </ol>
 *
 * <p><b>路径语义的统一口径</b>：
 * 文件路径一律是<b>沙箱工作目录内的相对路径</b>
 * （如 {@code report.txt}、{@code sub/report.txt}）。
 * 本类在转发给文件访问之前，先用<b>纯 POSIX 语义</b>做一次
 * <b>统一的逃逸校验与归一化</b>
 * （{@link #guardInsideWorkspace}）——
 * 归一化结果是一个<b>仍位于工作目录内</b>的相对路径。
 * 文件访问实现再把这个相对路径映射进<b>各自的坐标系</b>：
 * <ul>
 *   <li>容器后端：宿主工作目录 + 相对路径（绑定挂载）；</li>
 *   <li>集群后端：Pod 内工作目录根 + 相对路径（{@code kubectl exec}）。</li>
 * </ul>
 * 这样「两个后端的文件在哪」仍然是各自特有的（不能推翻上一轮的
 * {@link SandboxFileAccess} 分化），但「什么路径是危险的」
 * <b>只有一处定义</b>，不存在分叉的可能。
 *
 * <p><b>为什么用 POSIX 语义而非宿主 {@code java.nio.file.Path}</b>：
 * 沙箱内的路径本来就是 POSIX 形态，
 * 而宿主可能是 Windows —— 用宿主 {@code Path} 归一化它，
 * 会得到与沙箱内对不上的结果（Windows 下 {@code /etc/passwd}
 * 会被解析成带盘符的路径）。统一按 POSIX 归一化，
 * 使「宿主上算出来的路径」与「沙箱里看到的路径」一致。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与 spi 契约类型。
 */
public abstract class AbstractSandboxBackend implements SandboxBackend {

    /** 隔离标识 → 创建时生效的策略。 */
    private final Map<SandboxIsolationKey, SandboxPolicy> policies = new ConcurrentHashMap<>();

    /**
     * 根据 {@link SandboxPolicy#isolation()} 返回后端对应的隔离模式标识。
     *
     * <p><b>为什么要翻译而不是直接传枚举名</b>：
     * 不同执行环境表达「进程级隔离」与「独立虚机」的手段不同；
     * 平台侧只表达治理意图（{@code PROCESS} / {@code CONTAINER}），
     * 由后端把它翻译成真实启动参数。
     *
     * @param isolation 平台隔离模式；不可为 {@code null}
     * @return 后端隔离模式标识；不可为空白
     */
    protected String isolationArgument(SandboxPolicy.Isolation isolation) {
        return isolation.name().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 创建沙箱 —— 后端特有动作。
     *
     * <p>实现方负责把资源限制与隔离模式真实落到执行环境上。
     *
     * @param key     隔离标识
     * @param image   镜像标识
     * @param policy  沙箱策略
     * @param timeout 执行超时
     * @throws SandboxBackendException 创建失败时抛出
     */
    protected abstract void createBackend(
            SandboxIsolationKey key, String image, SandboxPolicy policy, Duration timeout);

    /**
     * 在沙箱内执行一条命令 —— 后端特有动作。
     *
     * @param key     隔离标识
     * @param command 命令行
     * @param timeout 超时
     * @return 执行结果
     * @throws SandboxBackendException 执行失败时抛出
     */
    protected abstract SandboxExecution executeInBackend(
            SandboxIsolationKey key, String command, Duration timeout);

    /**
     * 销毁沙箱 —— 后端特有动作。
     *
     * @param key 隔离标识
     * @throws SandboxBackendException 回收失败时抛出
     */
    protected abstract void destroyBackend(SandboxIsolationKey key);

    /**
     * 返回沙箱内文件访问 —— 后端特有动作。
     *
     * <p>两个后端的文件<b>位置不同</b>（容器：绑定挂载到宿主；
     * 集群：Pod 内 {@code emptyDir}），因此文件访问策略必须各自实现，
     * 但<b>调用方看到的契约完全一致</b>。
     *
     * @return 文件访问
     */
    protected abstract SandboxFileAccess fileAccess();

    /**
     * 文件操作前的后端前置检查 —— 后端特有动作。
     *
     * <p><b>为什么需要这个钩子</b>：某些后端的<b>全部</b>能力都经同一个外部 CLI 落地
     * （例如集群后端的文件操作全部经 {@code kubectl exec}）。
     * 该 CLI 缺失时，若仍尝试操作就会以<b>静默返回空列表</b>的方式失败 ——
     * 运维看不出「后端没跑起来」，只看得到「产物不见了」。
     * 因此这类后端必须能在文件操作前<b>明确失败并给出可诊断消息</b>。
     *
     * <p><b>默认实现</b>：不做检查。
     * 没有外部 CLI 依赖的后端（例如容器后端的宿主目录访问）无需任何前置条件。
     *
     * @throws SandboxBackendException 前置条件不满足时抛出
     */
    protected void beforeFileAccess() {
        // 默认无前置条件。
    }

    /**
     * 返回后端标识。
     *
     * @return 后端标识
     */
    @Override
    public abstract String id();

    /**
     * 判断后端在当前环境是否可用。
     *
     * @return 可用返回 {@code true}
     */
    @Override
    public abstract boolean available();

    /**
     * 创建阶段的独立超时预算（秒）。
     *
     * <p><b>为什么不能复用 {@link SandboxPolicy#timeoutSeconds()}</b>：
     * 那是<b>单条命令的执行超时</b>，可能短至 1~5 秒；
     * 而创建沙箱（拉取镜像 / 启动容器或虚机）在容器运行时上常需数十秒。
     * 若用执行超时约束创建，CLI 会在容器尚未启动完成时被强杀，
     * 留下 {@code Created} 状态的孤儿容器，且报错输出为空、极难诊断。
     */
    private static final Duration CREATE_TIMEOUT = Duration.ofSeconds(60);

    @Override
    public final SandboxInstance create(
            SandboxIsolationKey key, String image, SandboxPolicy policy) {
        requireKey(key);
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("镜像标识不能为空");
        }
        if (policy == null) {
            throw new IllegalArgumentException("沙箱策略不能为空");
        }
        // 创建超时与执行超时解耦 —— 创建预算至少覆盖创建阶段本身，
        // 且不得短于执行超时，避免长命令的场景下创建阶段先超时。
        Duration creationBudget = CREATE_TIMEOUT.compareTo(Duration.ofSeconds(policy.timeoutSeconds())) >= 0
                ? CREATE_TIMEOUT
                : Duration.ofSeconds(policy.timeoutSeconds());
        createBackend(key, image, policy, creationBudget);
        // 登记创建时生效的策略 —— 执行阶段的超时上限由它决定。
        policies.put(key, policy);
        return new SandboxInstance(key, image, id());
    }

    @Override
    public final SandboxExecution execute(SandboxIsolationKey key, String command) {
        requireKey(key);
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        SandboxPolicy policy = policyOf(key);
        return executeInBackend(key, command, Duration.ofSeconds(policy.timeoutSeconds()));
    }

    @Override
    public final boolean supportsSnapshot() {
        return supportsSnapshotBackend();
    }

    /**
     * 声明本后端是否支持快照 —— 默认 {@code false}，支持快照的子类覆写为 {@code true}。
     *
     * @return 支持快照返回 {@code true}
     */
    protected boolean supportsSnapshotBackend() {
        return false;
    }

    /**
     * 休眠沙箱并保存快照 —— 后端特有动作。
     *
     * <p>声明了 {@link #supportsSnapshot()} 的后端必须覆写本方法；
     * 其余后端保持默认拒绝，不让调用方误以为「休眠」已生效。
     *
     * @param key 隔离标识
     * @throws SandboxBackendException 后端不支持快照或保存失败时抛出
     */
    protected void suspendBackend(SandboxIsolationKey key) {
        throw new SandboxBackendException(
                "后端 " + id() + " 不支持快照休眠: " + key.compositeId());
    }

    /**
     * 从快照唤醒沙箱 —— 后端特有动作。
     *
     * @param key 隔离标识
     * @throws SandboxBackendException 后端不支持快照或恢复失败时抛出
     */
    protected void resumeBackend(SandboxIsolationKey key) {
        throw new SandboxBackendException(
                "后端 " + id() + " 不支持快照唤醒: " + key.compositeId());
    }

    @Override
    public final void suspend(SandboxIsolationKey key) {
        requireKey(key);
        policyOf(key);
        suspendBackend(key);
    }

    @Override
    public final void resume(SandboxIsolationKey key) {
        requireKey(key);
        policyOf(key);
        resumeBackend(key);
    }

    @Override
    public final void destroy(SandboxIsolationKey key) {
        requireKey(key);
        destroyBackend(key);
        // 未投递的临时文件随沙箱回收一并清理 ——
        // 各后端的清理方式不同（宿主目录删除 / 工作卷随工作负载释放），
        // 但调用时机一致。
        fileAccess().cleanup(key);
        policies.remove(key);
    }

    @Override
    public final List<String> listFiles(SandboxIsolationKey key) {
        requireKey(key);
        beforeFileAccess();
        return fileAccess().listFiles(key);
    }

    @Override
    public final byte[] readFile(SandboxIsolationKey key, String filePath) {
        requireKey(key);
        requireFilePath(filePath);
        beforeFileAccess();
        return fileAccess().readFile(key, guardInsideWorkspace(key, filePath));
    }

    @Override
    public final void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
        requireKey(key);
        requireFilePath(filePath);
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("投递目标不能为空");
        }
        beforeFileAccess();
        fileAccess().deliverArtifact(key, guardInsideWorkspace(key, filePath), target);
    }

    /**
     * 返回该沙箱当前生效的策略。
     *
     * <p><b>说明</b>：策略由平台侧能力持有并在创建时传入；
     * 后端把它登记下来，使执行阶段能取到超时上限
     * —— 执行超时必须真实生效，而不是只在策略对象里存在。
     *
     * @param key 隔离标识
     * @return 沙箱策略
     * @throws SandboxBackendException 沙箱未创建或已被回收时抛出
     */
    protected final SandboxPolicy policyOf(SandboxIsolationKey key) {
        SandboxPolicy policy = policies.get(key);
        if (policy == null) {
            throw new SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 未创建或已被回收，无法执行");
        }
        return policy;
    }

    /**
     * 校验文件路径不逃逸出沙箱工作目录 —— <b>安全边界，两个后端完全一致</b>。
     *
     * <p><b>为什么这是安全边界</b>：归一化后的路径必须仍位于本沙箱的工作目录内，
     * 否则 {@code ../../other-session} 就能读到别的会话的文件。
     *
     * <p><b>判定规则</b>（唯一一处定义，两个后端共用）：
     * <ol>
     *   <li>路径按 <b>POSIX 语义</b>归一化（解析 {@code .} 与 {@code ..}）；</li>
     *   <li>归一化后若仍含<b>任何</b> {@code ..} 片段（即逃出工作目录根），
     *       或以 {@code /} 开头（即试图用绝对路径越过工作目录），
     *       一律拒绝；</li>
     *   <li>通过校验后返回<b>相对工作目录的归一化路径</b>，
     *       供文件访问映射进各自坐标系。</li>
     * </ol>
     *
     * <p><b>为什么绝对路径一律拒绝</b>：沙箱内的绝对路径（如 {@code /etc/passwd}）
     * 不可能位于本沙箱的工作目录之下 —— 放行它等于给逃逸开了后门。
     * 文件访问实现随后会把相对路径挂到<b>自己的</b>工作目录根之下，
     * 结果仍然落在工作区内。
     *
     * @param key      隔离标识
     * @param filePath 文件路径（相对工作目录）
     * @return 归一化后的相对路径
     * @throws SandboxBackendException 路径逃逸出工作目录时抛出
     */
    protected final String guardInsideWorkspace(SandboxIsolationKey key, String filePath) {
        requireFilePath(filePath);
        if (isAbsolutePath(filePath)) {
            throw new SandboxBackendException(
                    "路径逃逸出沙箱 " + key.compositeId() + " 的工作目录，拒绝访问: " + filePath);
        }
        List<String> segments = new ArrayList<>();
        for (String segment : filePath.split("[/\\\\]")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                // 逐段回退时若已无上一级，说明要逃出工作目录 —— 直接拒绝。
                if (segments.isEmpty()) {
                    throw new SandboxBackendException(
                            "路径逃逸出沙箱 " + key.compositeId()
                                    + " 的工作目录，拒绝访问: " + filePath);
                }
                segments.remove(segments.size() - 1);
                continue;
            }
            segments.add(segment);
        }
        if (segments.isEmpty()) {
            throw new SandboxBackendException(
                    "路径逃逸出沙箱 " + key.compositeId() + " 的工作目录，拒绝访问: " + filePath);
        }
        return String.join("/", segments);
    }

    /**
     * 判断路径是否为<b>绝对路径</b>。
     *
     * <p><b>为什么必须覆盖盘符形态</b>：宿主可能是 Windows，
     * {@code C:\\Windows\\...} 在 Windows 上是绝对路径，
     * 而沙箱内的工作目录<b>永远</b>不以盘符开头。
     * 若只拦 {@code /} 与 {@code \\} 开头，
     * 容器后端（在 Windows 宿主上用 {@code Path.resolve}）会拒绝它、
     * 集群后端却会放行 —— <b>正是本轮要根除的那类分叉</b>。
     * 因此这里把盘符形态一并纳入拒绝口径，
     * 使两个后端在任何宿主操作系统上都给出同一结论。
     *
     * @param filePath 文件路径
     * @return 是否为绝对路径
     */
    private static boolean isAbsolutePath(String filePath) {
        if (filePath.startsWith("/") || filePath.startsWith("\\")) {
            return true;
        }
        // 盘符形态 —— 形如 "C:" 或 "C:/..." 或 "C:\..."。
        return filePath.length() >= 2
                && Character.isLetter(filePath.charAt(0))
                && filePath.charAt(1) == ':';
    }

    /**
     * 校验隔离标识非空。
     *
     * @param key 隔离标识
     * @throws IllegalArgumentException 隔离标识为空时抛出
     */
    protected static void requireKey(SandboxIsolationKey key) {
        if (key == null) {
            throw new IllegalArgumentException("沙箱隔离标识不能为空");
        }
    }

    /**
     * 校验文件路径非空。
     *
     * @param filePath 文件路径
     * @throws IllegalArgumentException 文件路径为空白时抛出
     */
    protected static void requireFilePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
    }
}
