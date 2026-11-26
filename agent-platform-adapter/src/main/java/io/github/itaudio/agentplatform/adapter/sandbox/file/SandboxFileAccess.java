package io.github.itaudio.agentplatform.adapter.sandbox.file;

import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.util.List;

/**
 * 沙箱内文件操作 —— <b>按执行环境分化的文件访问策略</b>。
 *
 * <p><b>为什么必须有这一层</b>：沙箱里的文件<b>在哪里</b>，取决于执行环境：
 * <ul>
 *   <li>容器化后端把工作目录<b>绑定挂载</b>到宿主 ——
 *       宿主可以直接读写该目录下的文件；</li>
 *   <li>编排集群后端的工作区是 Pod 内的 {@code emptyDir} 工作卷 ——
 *       <b>宿主文件系统上根本没有这份文件</b>，
 *       宿主上的 {@code java.io.tmpdir} 只是一个永远为空的同名前缀目录。</li>
 * </ul>
 * 若两者共用一套宿主 {@code java.nio.file} 路径逻辑，
 * 则集群后端的产物投递<b>恒返回空列表</b>、文件读取<b>恒报不存在</b> ——
 * 整条产物链路在生产后端上静默失效，而容器后端因绑定挂载恰好可用，
 * <b>把这个分叉彻底掩盖住了</b>。
 *
 * <p><b>因此本接口把「文件在哪、怎么读」从后端里抽出来</b>：
 * 每个后端给出自己的实现，而<b>不复用</b>彼此的路径实现 ——
 * 集群侧的文件必须经 {@code kubectl exec} 在 Pod 内完成，与宿主路径无关。
 *
 * <p><b>路径语义约定</b>（两个实现一致）：
 * {@code filePath} 是<b>沙箱工作目录内的相对路径</b>，
 * 且<b>已由后端骨架完成逃逸校验与归一化</b>
 * （见 {@code AbstractSandboxBackend.guardInsideWorkspace}）——
 * 实现方<b>不需要</b>再做路径穿越防护，但仍须
 * <b>把相对路径挂到自己的工作目录根之下</b>，
 * 不得把调用方传入的片段直接拼进命令或路径。
 *
 * <p><b>{@link #listFiles} 返回的也是<b>沙箱内路径</b>（同一坐标系）</b>，
 * 因此调用方可以把列表结果直接喂回 {@link #readFile} 与 {@link #deliverArtifact}。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与 spi 契约类型。
 */
public interface SandboxFileAccess {

    /**
     * 列出沙箱工作目录下的全部文件。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     * @return 沙箱内的文件路径列表；工作目录不存在时返回空列表
     * @throws io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.SandboxBackendException
     *         列举失败时抛出
     */
    List<String> listFiles(SandboxIsolationKey key);

    /**
     * 读取沙箱内某个文件的字节内容。
     *
     * @param key      隔离标识（含会话维度）；不可为 {@code null}
     * @param filePath 沙箱内的文件路径（相对工作目录）；不可为空白
     * @return 文件内容
     * @throws io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.SandboxBackendException
     *         文件不存在或读取失败时抛出
     */
    byte[] readFile(SandboxIsolationKey key, String filePath);

    /**
     * 把沙箱内的文件投递到目标位置。
     *
     * @param key      隔离标识（含会话维度）；不可为 {@code null}
     * @param filePath 沙箱内的文件路径（相对工作目录）；不可为空白
     * @param target   投递目标（宿主侧路径）；不可为空白
     * @throws io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend.SandboxBackendException
     *         文件不存在或投递失败时抛出
     */
    void deliverArtifact(SandboxIsolationKey key, String filePath, String target);

    /**
     * 回收沙箱时清理临时文件。
     *
     * @param key 隔离标识（含会话维度）；不可为 {@code null}
     */
    void cleanup(SandboxIsolationKey key);
}
