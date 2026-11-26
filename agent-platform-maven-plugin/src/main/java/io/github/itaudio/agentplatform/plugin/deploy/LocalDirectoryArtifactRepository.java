package io.github.itaudio.agentplatform.plugin.deploy;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * 本地目录形态的制品仓库 —— 把制品包复制到仓库根目录下的坐标路径。
 *
 * <p><b>落地路径</b>：{@code <仓库根>/<groupId 路径化>/<artifactId>/<version>/}，
 * 与 Nexus 的目录布局习惯一致 —— 于是本地目录仓库产出的结构，
 * 推到 Nexus 时路径不需要重排。
 *
 * <p><b>「仓库不可达」如何被真实地模拟</b>：
 * 本实现把「仓库根目录<b>不存在</b>」视为仓库不可达 ——
 * 它不会替用户创建仓库根目录。构建机上仓库没配好、路径写错、
 * 挂载点掉了，都会落到这个状态。
 * 这不是测试专用的开关，而是「仓库地址指的地方真的能用吗」的自然判定。
 *
 * <p><b>失败无残留</b>：推送在<b>临时目录</b>里完成，成功后才整体搬到目标位置 ——
 * 复制中途失败不会在仓库里留下半个制品。
 *
 * <p><b>凭据不参与本地目录形态</b>：本地目录仓库不需要鉴权。
 * 需要鉴权的形态（HTTP Nexus）由各自的实现在内部读取凭据。
 */
public final class LocalDirectoryArtifactRepository implements ArtifactRepository {

    /** 仓库根目录。 */
    private final Path repositoryRoot;

    /** 临时目录前缀 —— 失败时必须被清理。 */
    private static final String TEMP_PREFIX = "agent-deploy-tmp-";

    /**
     * 构造仓库。
     *
     * @param repositoryRoot 仓库根目录
     */
    public LocalDirectoryArtifactRepository(Path repositoryRoot) {
        if (repositoryRoot == null) {
            throw new IllegalArgumentException("制品仓库根目录不能为空");
        }
        this.repositoryRoot = repositoryRoot.toAbsolutePath().normalize();
    }

    @Override
    public void push(Path packageDirectory, String coordinates) {
        // <b>为什么先判仓库、后判制品包</b>：仓库不可达是更根本的条件 ——
        // 仓库都不在时，「制品包目录不存在」这个报错会把人引向错误的方向
        // （去检查制品包，而不是去检查仓库地址）。
        if (!Files.isDirectory(repositoryRoot)) {
            throw new ArtifactRepositoryException(
                    "制品仓库不可达: " + repositoryRoot + "（目录不存在）。"
                            + "请检查 agent-platform-config.json 的 nexus 段配置的仓库地址，"
                            + "或先创建该目录。");
        }
        if (packageDirectory == null || !Files.isDirectory(packageDirectory)) {
            throw new ArtifactRepositoryException(
                    "制品包目录不存在，无法推送: " + packageDirectory);
        }

        Path target = resolveTarget(coordinates);
        Path parent = target.getParent();
        Path temporary = null;
        boolean succeeded = false;
        try {
            Files.createDirectories(parent);
            temporary = Files.createTempDirectory(parent, TEMP_PREFIX);
            copyDirectory(packageDirectory, temporary);
            succeeded = true;
        } catch (IOException exception) {
            throw new ArtifactRepositoryException(
                    "推送到制品仓库失败: " + repositoryRoot + "（坐标 " + coordinates + "）", exception);
        } finally {
            if (!succeeded && temporary != null) {
                deleteQuietly(temporary);
            }
        }

        try {
            if (Files.exists(target)) {
                deleteRecursively(target);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException exception) {
            deleteQuietly(temporary);
            throw new ArtifactRepositoryException(
                    "推送到制品仓库失败: " + repositoryRoot + "（坐标 " + coordinates + "）", exception);
        }
    }

    @Override
    public void remove(String coordinates) {
        Path target = resolveTarget(coordinates);
        try {
            deleteRecursively(target);
        } catch (IOException exception) {
            throw new ArtifactRepositoryException(
                    "撤销制品推送失败: " + target, exception);
        }
    }

    @Override
    public boolean contains(String coordinates) {
        Path target = resolveTarget(coordinates);
        return Files.isDirectory(target) && Files.isRegularFile(target.resolve("manifest.json"));
    }

    @Override
    public String location() {
        return repositoryRoot.toString();
    }

    /**
     * 本地目录仓库不需要鉴权 —— 它没有鉴权机制。
     *
     * <p>因此调用方（{@code agent:deploy}）不会为它解析发布凭据：
     * 要求一份用不上的凭据，只会把「推到本机构建机共享目录」这条合法的
     * 内网构建路径挡在门外。
     *
     * @return 恒为 {@code false}
     */
    @Override
    public boolean requiresCredentials() {
        return false;
    }

    /**
     * 解析坐标对应的落地目录。
     *
     * @param coordinates 制品坐标
     * @return 落地目录
     */
    private Path resolveTarget(String coordinates) {
        String[] parts = coordinates.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException("制品坐标格式非法: " + coordinates);
        }
        Path target = repositoryRoot;
        for (String groupPart : parts[0].split("\\.")) {
            target = target.resolve(groupPart);
        }
        return target.resolve(parts[1]).resolve(parts[2]);
    }

    /**
     * 递归复制目录。
     *
     * @param source 源目录
     * @param target 目标目录
     * @throws IOException 复制失败时抛出
     */
    private static void copyDirectory(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(
                    Path directory, BasicFileAttributes attributes) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(directory).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(
                    Path file, BasicFileAttributes attributes) throws IOException {
                Files.copy(file,
                        target.resolve(source.relativize(file).toString()),
                        StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 递归删除目录（幂等）。
     *
     * @param directory 目录
     * @throws IOException 删除失败时抛出
     */
    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(
                    Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(
                    Path visited, IOException exception) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 递归删除目录，忽略删除过程中的 IO 异常。
     *
     * <p><b>为什么清理失败可以忽略</b>：这个方法只在<b>失败路径</b>上被调用
     * —— 推送已经失败，原始错误才是根因。清理失败若再抛一次，
     * 反而会掩盖「仓库不可达」这个真正的原因。
     * 但它也不会被完全遗忘：残留的临时目录名带固定前缀，
     * 可被运维直接搜出来清理。
     *
     * @param directory 目录
     */
    private static void deleteQuietly(Path directory) {
        try {
            deleteRecursively(directory);
        } catch (IOException ignored) {
            // 清理失败不掩盖原始错误 —— 见 javadoc。
        }
    }
}
