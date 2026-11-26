package io.github.itaudio.agentplatform.adapter.skill.git;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 版本控制仓库技能来源 —— 以 {@code git} CLI 调用实现。
 *
 * <p><b>内置来源之一</b>（5.13）：与 {@code JdbcSkillRepository} 并列
 * 构成「版本控制仓库 + 关系型数据库仓库」两种来源。
 * 两者实现同一份 {@link SkillRepository} 契约，
 * 切换来源时<b>同一份智能体定义无需修改</b>。
 *
 * <p><b>为什么用 CLI 而不是 Git SDK</b>（环境约束）：
 * 内网 Maven 拉不到 JGit 这类构件；而 CLI 调用已能覆盖
 * 「克隆 / 读取目录树 / 读文件」的全部需要。
 * 它同时保证 adapter 的公开 API 上不出现任何第三方类型。
 *
 * <p><b>技能以带名称与描述的资源形式存在</b>：
 * 本实现以<b>目录</b>为技能单元 —— 目录下必须有 {@code SKILL.md}，
 * 其头部为 YAML 风格的 front matter：
 * <pre>
 * ---
 * name: 数据分析
 * description: 对结构化数据做汇总与图表绘制
 * ---
 * 技能正文……
 * </pre>
 * front matter 缺失名称或描述 → 视为非法技能资源，
 * <b>加载失败并给出可定位原因</b>，SHALL NOT 静默跳过。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class GitSkillRepository implements SkillRepository {

    /** 来源标识 —— 与 {@code skills.source} 的枚举取值逐字一致。 */
    public static final String SOURCE_ID = "GIT";

    /** 技能清单文件名 —— 目录下该文件承载技能的名称与描述。 */
    public static final String SKILL_MANIFEST_FILE = "SKILL.md";

    /** 命令行调用器。 */
    private final CommandLineRunner runner;

    /** git 可执行文件名。 */
    private final String gitExecutable;

    /** 仓库地址。 */
    private final String repositoryUrl;

    /** 技能所在子目录（相对于仓库根）；为空表示仓库根下即为技能目录。 */
    private final String skillsDirectory;

    /** 本地工作副本目录 —— git 仓库被检出到此处。 */
    private final Path workDirectory;

    /** 技能文件名后缀 —— 只加载该后缀的文件。 */
    private final String manifestSuffix;

    /**
     * 创建版本控制仓库技能来源。
     *
     * @param runner          命令行调用器；不可为 {@code null}
     * @param repositoryUrl   仓库地址；不可为空白
     * @param workDirectory   本地工作副本目录；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GitSkillRepository(
            CommandLineRunner runner, String repositoryUrl, Path workDirectory) {
        this(runner, repositoryUrl, workDirectory, "git", "", SKILL_MANIFEST_FILE);
    }

    /**
     * 创建版本控制仓库技能来源。
     *
     * @param runner           命令行调用器；不可为 {@code null}
     * @param repositoryUrl    仓库地址；不可为空白
     * @param workDirectory    本地工作副本目录；不可为 {@code null}
     * @param gitExecutable    git 可执行文件名；不可为空白
     * @param skillsDirectory  技能所在子目录；可为空串（表示仓库根）
     * @param manifestSuffix   技能文件名后缀；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public GitSkillRepository(
            CommandLineRunner runner,
            String repositoryUrl,
            Path workDirectory,
            String gitExecutable,
            String skillsDirectory,
            String manifestSuffix) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (repositoryUrl == null || repositoryUrl.isBlank()) {
            throw new IllegalArgumentException("仓库地址不能为空");
        }
        if (workDirectory == null) {
            throw new IllegalArgumentException("本地工作副本目录不能为空");
        }
        if (gitExecutable == null || gitExecutable.isBlank()) {
            throw new IllegalArgumentException("git 可执行文件名不能为空");
        }
        if (manifestSuffix == null || manifestSuffix.isBlank()) {
            throw new IllegalArgumentException("技能文件名后缀不能为空");
        }
        this.runner = runner;
        this.repositoryUrl = repositoryUrl.trim();
        this.workDirectory = workDirectory;
        this.gitExecutable = gitExecutable.trim();
        this.skillsDirectory = skillsDirectory == null ? "" : skillsDirectory.trim();
        this.manifestSuffix = manifestSuffix.trim();
    }

    @Override
    public String id() {
        return SOURCE_ID;
    }

    @Override
    public List<SkillDescriptor> load() {
        // ① 确保工作副本就位 —— 仓库不可达时抛可定位的异常。
        ensureWorkCopy();
        // ② 扫描技能目录 —— 每个含清单文件的子目录是一个技能。
        Path skillsRoot = skillsDirectory.isEmpty()
                ? workDirectory
                : workDirectory.resolve(skillsDirectory);
        if (!Files.isDirectory(skillsRoot)) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 的技能目录不存在: " + skillsRoot);
        }
        List<SkillDescriptor> descriptors = new ArrayList<>();
        List<Path> manifests;
        try (Stream<Path> paths = Files.walk(skillsRoot)) {
            manifests = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(manifestSuffix))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException exception) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 扫描技能目录失败: " + skillsRoot, exception);
        }
        for (Path manifest : manifests) {
            descriptors.add(descriptorOf(manifest));
        }
        return List.copyOf(descriptors);
    }

    /**
     * 确保本地工作副本就位 —— 必要时克隆仓库。
     *
     * <p><b>仓库不可达时必须失败</b>：SHALL NOT 静默忽略 ——
     * 静默忽略会让「配了 Git 来源却从未真正拉取过」这件事无法察觉。
     *
     * @throws SkillRepositoryException 克隆或检出失败时抛出
     */
    private void ensureWorkCopy() {
        if (Files.isDirectory(workDirectory.resolve(".git"))) {
            // 工作副本已存在 —— 拉取最新内容。
            CommandLineRunner.Result fetch = run(
                    CommandLineRunner.command(gitExecutable, "fetch", "--all"), null);
            if (!fetch.succeeded()) {
                throw new SkillRepositoryException(
                        "技能来源 " + SOURCE_ID + " 拉取仓库失败: " + repositoryUrl
                                + "，输出: " + fetch.output().trim());
            }
            CommandLineRunner.Result reset = run(
                    CommandLineRunner.command(
                            gitExecutable, "reset", "--hard", "origin/HEAD"), null);
            if (!reset.succeeded()) {
                throw new SkillRepositoryException(
                        "技能来源 " + SOURCE_ID + " 检出工作副本失败: " + repositoryUrl
                                + "，输出: " + reset.output().trim());
            }
            return;
        }
        try {
            Files.createDirectories(workDirectory.getParent() == null
                    ? workDirectory
                    : workDirectory.getParent());
        } catch (IOException exception) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 无法创建工作副本目录: " + workDirectory, exception);
        }
        CommandLineRunner.Result clone = run(
                CommandLineRunner.command(
                        gitExecutable, "clone", "--depth", "1", repositoryUrl,
                        workDirectory.toString()),
                null);
        if (!clone.succeeded()) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 克隆仓库失败: " + repositoryUrl
                            + "，输出: " + clone.output().trim());
        }
    }

    /**
     * 从技能清单文件构造技能描述。
     *
     * @param manifest 清单文件路径
     * @return 技能描述
     * @throws SkillRepositoryException 清单格式非法时抛出
     */
    private SkillDescriptor descriptorOf(Path manifest) {
        String text;
        try {
            text = Files.readString(manifest, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 读取技能清单失败: " + manifest, exception);
        }
        Map<String, String> frontMatter = parseFrontMatter(text, manifest);
        String name = frontMatter.get("name");
        String description = frontMatter.get("description");
        if (name == null || name.isBlank()) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 的技能清单缺少 name: " + manifest);
        }
        if (description == null || description.isBlank()) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 的技能清单缺少 description: " + manifest);
        }
        String content = stripFrontMatter(text);
        String skillId = manifest.getParent() == null
                ? manifest.getFileName().toString()
                : manifest.getParent().getFileName().toString();
        return new SkillDescriptor(skillId, name, description, content, SOURCE_ID);
    }

    /**
     * 解析技能清单的头部元数据。
     *
     * @param text     清单全文
     * @param manifest 清单文件路径（用于错误定位）
     * @return 键 → 值 的映射
     * @throws SkillRepositoryException 头部格式非法时抛出
     */
    private static Map<String, String> parseFrontMatter(String text, Path manifest) {
        Map<String, String> values = new LinkedHashMap<>();
        String stripped = text.stripLeading();
        if (!stripped.startsWith("---")) {
            // 无头部 —— 名称与描述缺失，由调用方报出可定位错误。
            return values;
        }
        int end = stripped.indexOf("\n---", 3);
        if (end < 0) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 的技能清单头部未闭合: " + manifest);
        }
        String header = stripped.substring(3, end);
        for (String line : header.lines().toList()) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int separator = trimmed.indexOf(':');
            if (separator <= 0) {
                throw new SkillRepositoryException(
                        "技能来源 " + SOURCE_ID + " 的技能清单头部格式非法: " + manifest
                                + "，行: " + trimmed);
            }
            String key = trimmed.substring(0, separator).trim();
            String value = trimmed.substring(separator + 1).trim();
            values.put(key, value);
        }
        return values;
    }

    /**
     * 剥去技能清单的头部，返回技能正文。
     *
     * @param text 清单全文
     * @return 技能正文
     */
    private static String stripFrontMatter(String text) {
        String stripped = text.stripLeading();
        if (!stripped.startsWith("---")) {
            return text.trim();
        }
        int end = stripped.indexOf("\n---", 3);
        if (end < 0) {
            return text.trim();
        }
        int bodyStart = stripped.indexOf('\n', end + 1);
        if (bodyStart < 0) {
            return "";
        }
        return stripped.substring(bodyStart + 1).trim();
    }

    /**
     * 执行一条 git 命令。
     *
     * @param command 命令及参数
     * @param timeout 超时；{@code null} 表示用默认超时
     * @return 执行结果
     * @throws SkillRepositoryException 命令无法启动时抛出
     */
    private CommandLineRunner.Result run(List<String> command, java.time.Duration timeout) {
        try {
            return runner.run(command, timeout);
        } catch (IOException exception) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 执行 git 命令失败: "
                            + String.join(" ", command), exception);
        }
    }
}
