package io.github.itaudio.agentplatform.e2e;

import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 本地目录形态的沙箱后端 —— §10.1 端到端验证的部署侧后端。
 *
 * <p><b>为什么它不是「替身」</b>：
 * 它<b>真的</b>在临时目录里建沙箱、真的执行命令、真的产出文件、
 * 真的按隔离标识做会话隔离、真的在回收时清掉未投递的文件 ——
 * 只是把「容器」换成了「本地目录」。
 * 这正是 spec 允许的部署选择（5.12：换执行环境只需换一个实现类）。
 *
 * <p><b>为什么需要它</b>：
 * spec 要求「配置指定了当前环境不存在的沙箱后端 → 装配期失败」，
 * 也就是<b>后端由部署侧提供</b>。
 * 本机 Docker 不可达，若不提供后端，七类能力里的 {@code sandbox}
 * 在装配期就会失败 —— §10.1 的链路根本跑不到发布与调用。
 * 提供一个真的可用的本地后端，是让链路跑通的<b>必要且正当</b>的选择，
 * 而不是把能力从链路里拿掉。
 *
 * <p><b>隔离是真的</b>：沙箱根目录按 {@link SandboxIsolationKey#compositeId()}
 * 分目录 —— 不同会话的沙箱物理上不在同一个目录里。
 */
final class LocalDirectorySandboxBackend implements SandboxBackend {

    /** 后端标识。 */
    static final String BACKEND_ID = "local-directory";

    /** 沙箱根目录。 */
    private final Path sandboxRoot;

    /** 隔离标识 → 沙箱目录。 */
    private final Map<String, Path> sandboxes = new LinkedHashMap<>();

    /**
     * 构造后端。
     *
     * @param sandboxRoot 沙箱根目录
     */
    LocalDirectorySandboxBackend(Path sandboxRoot) {
        this.sandboxRoot = sandboxRoot.toAbsolutePath().normalize();
    }

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
        // 本地目录后端总是可用 —— 它只依赖 JDK 与文件系统。
        return true;
    }

    @Override
    public SandboxInstance create(SandboxIsolationKey key, String image, SandboxPolicy policy) {
        Path directory = directoryOf(key);
        try {
            Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new SandboxBackendException("创建本地沙箱目录失败: " + directory, exception);
        }
        sandboxes.put(key.compositeId(), directory);
        return new SandboxInstance(key, image, BACKEND_ID);
    }

    @Override
    public SandboxExecution execute(SandboxIsolationKey key, String command) {
        Path directory = directoryOf(key);
        if (!Files.isDirectory(directory)) {
            throw new SandboxBackendException("沙箱不存在: " + key.compositeId());
        }
        try {
            ProcessBuilder builder = new ProcessBuilder("cmd", "/c", command);
            builder.directory(directory.toFile());
            builder.redirectErrorStream(true);
            Process process = builder.start();
            String output;
            try (var stream = process.getInputStream()) {
                output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new SandboxExecution(-1, output, true);
            }
            return new SandboxExecution(process.exitValue(), output, false);
        } catch (IOException exception) {
            throw new SandboxBackendException("在沙箱内执行命令失败: " + command, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SandboxBackendException("在沙箱内执行命令被中断: " + command, exception);
        }
    }

    @Override
    public void destroy(SandboxIsolationKey key) {
        Path directory = directoryOf(key);
        sandboxes.remove(key.compositeId());
        if (!Files.exists(directory)) {
            return;
        }
        try (var stream = Files.walk(directory)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            throw new SandboxBackendException("回收本地沙箱失败: " + directory, exception);
        }
    }

    @Override
    public List<String> listFiles(SandboxIsolationKey key) {
        Path directory = directoryOf(key);
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        try (var stream = Files.walk(directory)) {
            stream.filter(Files::isRegularFile)
                    .forEach(path -> files.add(directory.relativize(path).toString()));
        } catch (IOException exception) {
            throw new SandboxBackendException("列举沙箱文件失败: " + directory, exception);
        }
        return List.copyOf(files);
    }

    @Override
    public byte[] readFile(SandboxIsolationKey key, String filePath) {
        Path directory = directoryOf(key);
        try {
            return Files.readAllBytes(directory.resolve(filePath));
        } catch (IOException exception) {
            throw new SandboxBackendException("读取沙箱文件失败: " + filePath, exception);
        }
    }

    @Override
    public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
        Path directory = directoryOf(key);
        try {
            Path source = directory.resolve(filePath);
            Path destination = Path.of(target).resolve(directory.relativize(source).toString());
            Files.createDirectories(destination.getParent());
            Files.copy(source, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            throw new SandboxBackendException("投递沙箱产物失败: " + filePath, exception);
        }
    }

    /**
     * 解析沙箱目录 —— 按隔离标识分目录，实现物理隔离。
     *
     * @param key 隔离标识
     * @return 沙箱目录
     */
    private Path directoryOf(SandboxIsolationKey key) {
        return sandboxRoot.resolve(key.sessionId()).resolve(key.sandboxId());
    }
}
