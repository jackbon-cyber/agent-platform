package io.github.itaudio.agentplatform.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 制品包的内容组装与校验值计算。
 *
 * <p><b>为什么抽成独立类</b>：
 * 「包里有定义文件、工具类产物、技能资源与描述清单」与
 * 「内容校验值随内容变化」这两条都必须能被<b>单元测试</b>证明，
 * 而 Mojo 依赖 Maven 运行时、很难驱动。抽出来后本类零 Maven 依赖。
 *
 * <p><b>失败路径无残留</b>：{@link #assemble} 先在<b>临时目录</b>里把整包组装好，
 * 再整体移动到目标目录。任何一步失败都删掉临时目录 ——
 * 绝不会留下「半个包」让下游引用方拿到残缺制品。
 */
public final class AgentPackageAssembler {

    /** 包内定义文件相对路径。 */
    public static final String SPEC_ENTRY = "agent.yaml";

    /** 包内描述清单相对路径。 */
    public static final String MANIFEST_ENTRY = "manifest.json";

    /** 包内工具类产物目录。 */
    public static final String LIB_DIRECTORY = "lib";

    /** 包内技能资源目录。 */
    public static final String SKILLS_DIRECTORY = "skills";

    /** 临时目录前缀 —— 失败时必须被清理。 */
    private static final String TEMP_PREFIX = "agent-package-tmp-";

    private AgentPackageAssembler() {
    }

    /**
     * 组装制品包。
     *
     * @param targetDirectory 目标目录
     * @param specFile 定义文件源
     * @param classesDirectory 工具类编译产物目录（可为 {@code null}）
     * @param skillsDirectory 技能资源目录（可为 {@code null}）
     * @param manifest 描述清单
     * @throws IOException 读写失败时抛出；失败时目标目录<b>不会</b>留下半成品
     */
    public static void assemble(
            Path targetDirectory,
            Path specFile,
            Path classesDirectory,
            Path skillsDirectory,
            AgentManifest manifest) throws IOException {
        Path parent = targetDirectory.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempDirectory(parent, TEMP_PREFIX);
        boolean succeeded = false;
        try {
            copyFile(specFile, temporary.resolve(SPEC_ENTRY));
            if (classesDirectory != null && Files.isDirectory(classesDirectory)) {
                copyDirectory(classesDirectory, temporary.resolve(LIB_DIRECTORY));
            }
            if (skillsDirectory != null && Files.isDirectory(skillsDirectory)) {
                copyDirectory(skillsDirectory, temporary.resolve(SKILLS_DIRECTORY));
            }
            writeManifest(temporary.resolve(MANIFEST_ENTRY), manifest);
            succeeded = true;
        } finally {
            if (!succeeded) {
                deleteRecursively(temporary);
            }
        }

        // 组装成功后才落到目标位置 —— 中途失败不会留下半成品。
        if (Files.exists(targetDirectory)) {
            deleteRecursively(targetDirectory);
        }
        Files.move(temporary, targetDirectory, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * 把目录压成 zip 压缩包。
     *
     * <p><b>为什么需要这一步</b>：Maven 的 {@code install} 只能安装<b>文件</b>。
     * 而「制品包可被其它工程以 {@code <dependency>} 引用」要求制品是一个
     * 可解析的构件文件。压缩包解开后就是包的目录结构 ——
     * 定义文件、工具类产物、技能资源与描述清单，一样不少。
     *
     * <p><b>失败路径无残留</b>：压缩失败时删除半成品压缩包。
     *
     * @param sourceDirectory 源目录
     * @param targetArchive 目标压缩包
     * @throws IOException 压缩失败时抛出
     */
    public static void zipDirectory(Path sourceDirectory, Path targetArchive) throws IOException {
        Files.createDirectories(targetArchive.toAbsolutePath().getParent());
        Files.deleteIfExists(targetArchive);
        try (var output = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(targetArchive))) {
            List<Path> files = new ArrayList<>();
            try (var stream = Files.walk(sourceDirectory)) {
                stream.filter(Files::isRegularFile).sorted().forEach(files::add);
            }
            for (Path file : files) {
                String relative = sourceDirectory.relativize(file).toString()
                        .replace('\\', '/');
                var entry = new java.util.zip.ZipEntry(relative);
                // 固定时间戳 —— 同样的内容压出同样的包，便于复现与比对。
                entry.setTime(0L);
                output.putNextEntry(entry);
                Files.copy(file, output);
                output.closeEntry();
            }
        } catch (IOException exception) {
            Files.deleteIfExists(targetArchive);
            throw exception;
        }
    }

    /**
     * 计算包内所有文件内容的 SHA-256 汇总校验值。
     *
     * <p><b>汇总方式</b>：按相对路径<b>排序</b>后逐个计算文件内容的 SHA-256，
     * 再把「相对路径 + 摘要」按序拼接后取一次 SHA-256。
     * 排序保证结果与文件系统的遍历顺序无关 —— 同一份内容在不同机器上得到同一个校验值。
     *
     * @param packageDirectory 包目录
     * @param excludedRelativePath 需要排除的相对路径（如描述清单自身）；{@code null} 表示不排除
     * @return 十六进制小写校验值
     * @throws IOException 读取失败时抛出
     */
    public static String computeChecksum(Path packageDirectory, String excludedRelativePath)
            throws IOException {
        Map<String, Path> entries = new LinkedHashMap<>();
        collectFiles(packageDirectory, "", entries);
        List<String> sortedPaths = new ArrayList<>(entries.keySet());
        sortedPaths.sort(Comparator.naturalOrder());

        MessageDigest digest = newDigest();
        for (String relative : sortedPaths) {
            if (relative.equals(excludedRelativePath)) {
                continue;
            }
            Path file = entries.get(relative);
            digest.update(relative.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(sha256(file));
            digest.update((byte) 0);
        }
        return toHex(digest.digest());
    }

    /**
     * 计算包内所有文件内容的 SHA-256 汇总校验值。
     *
     * @param packageDirectory 包目录
     * @return 十六进制小写校验值
     * @throws IOException 读取失败时抛出
     */
    public static String computeChecksum(Path packageDirectory) throws IOException {
        return computeChecksum(packageDirectory, null);
    }

    /**
     * 列出包内所有文件的相对路径（已排序）。
     *
     * @param packageDirectory 包目录
     * @return 相对路径列表
     * @throws IOException 遍历失败时抛出
     */
    public static List<String> listEntries(Path packageDirectory) throws IOException {
        Map<String, Path> entries = new LinkedHashMap<>();
        collectFiles(packageDirectory, "", entries);
        List<String> sortedPaths = new ArrayList<>(entries.keySet());
        sortedPaths.sort(Comparator.naturalOrder());
        return List.copyOf(sortedPaths);
    }

    /**
     * 递归收集目录下的所有文件。
     *
     * @param directory 目录
     * @param prefix 相对路径前缀
     * @param sink 收集器
     * @throws IOException 遍历失败时抛出
     */
    private static void collectFiles(
            Path directory, String prefix, Map<String, Path> sink) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (var stream = Files.list(directory)) {
            List<Path> children = stream.sorted().toList();
            for (Path child : children) {
                String name = child.getFileName().toString();
                String relative = prefix.isEmpty() ? name : prefix + "/" + name;
                if (Files.isDirectory(child)) {
                    collectFiles(child, relative, sink);
                } else {
                    sink.put(relative, child);
                }
            }
        }
    }

    /**
     * 复制单个文件。
     *
     * @param source 源文件
     * @param target 目标文件
     * @throws IOException 复制失败时抛出
     */
    private static void copyFile(Path source, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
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
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                    throws IOException {
                Files.createDirectories(target.resolve(source.relativize(directory).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.copy(file,
                        target.resolve(source.relativize(file).toString()),
                        StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 写入描述清单。
     *
     * @param target 目标文件
     * @param manifest 描述清单
     * @throws IOException 写入失败时抛出
     */
    private static void writeManifest(Path target, AgentManifest manifest) throws IOException {
        Files.createDirectories(target.getParent());
        Files.writeString(target, AgentManifestJson.write(manifest), StandardCharsets.UTF_8);
    }

    /**
     * 递归删除目录。
     *
     * @param directory 目录
     * @throws IOException 删除失败时抛出
     */
    public static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path visited, IOException exception)
                    throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * 计算单个文件的 SHA-256。
     *
     * @param file 文件
     * @return 摘要字节
     * @throws IOException 读取失败时抛出
     */
    private static byte[] sha256(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }

    /**
     * 创建 SHA-256 摘要器。
     *
     * @return 摘要器
     */
    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", exception);
        }
    }

    /**
     * 字节数组转十六进制小写。
     *
     * @param bytes 字节数组
     * @return 十六进制字符串
     */
    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }
}
