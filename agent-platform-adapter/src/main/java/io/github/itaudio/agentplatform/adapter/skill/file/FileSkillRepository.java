package io.github.itaudio.agentplatform.adapter.skill.file;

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
 * 文件目录技能来源 —— 内置的<b>第三种</b>技能来源。
 *
 * <p><b>为什么是第三种来源</b>：spec 要求「平台 SHALL 支持从<b>至少三种</b>来源
 * 加载技能」，验收场景（5.13）要求「智能体配置了<b>三类</b>技能仓库来源」时
 * 平台从各来源加载并汇总为可用技能集。
 * 本类提供<b>不依赖任何外部系统</b>的第三种来源 ——
 * 与版本控制仓库（{@code GIT}）、关系型数据库仓库（{@code DB}）并列，
 * 使「三类来源」在<b>无外部环境</b>时也能被真实验证。
 *
 * <p><b>技能资源形态与 Git 来源一致</b>：技能以<b>目录</b>为单元，
 * 目录下必须有 {@code SKILL.md}，其头部为 YAML 风格的 front matter
 * （{@code name} 与 {@code description} 必填）——
 * 换来源不换技能资源的语义。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FileSkillRepository implements SkillRepository {

    /** 来源标识 —— 与 {@code skills.source} 的枚举取值逐字一致。 */
    public static final String SOURCE_ID = "FILE";

    /** 技能清单文件名。 */
    public static final String SKILL_MANIFEST_FILE = "SKILL.md";

    /** 技能根目录。 */
    private final Path skillsRoot;

    /** 技能文件名后缀 —— 只加载该后缀的文件。 */
    private final String manifestSuffix;

    /**
     * 创建文件目录技能来源。
     *
     * @param skillsRoot 技能根目录；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FileSkillRepository(Path skillsRoot) {
        this(skillsRoot, SKILL_MANIFEST_FILE);
    }

    /**
     * 创建文件目录技能来源。
     *
     * @param skillsRoot     技能根目录；不可为 {@code null}
     * @param manifestSuffix 技能文件名后缀；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FileSkillRepository(Path skillsRoot, String manifestSuffix) {
        if (skillsRoot == null) {
            throw new IllegalArgumentException("技能根目录不能为空");
        }
        if (manifestSuffix == null || manifestSuffix.isBlank()) {
            throw new IllegalArgumentException("技能文件名后缀不能为空");
        }
        this.skillsRoot = skillsRoot;
        this.manifestSuffix = manifestSuffix.trim();
    }

    @Override
    public String id() {
        return SOURCE_ID;
    }

    @Override
    public List<SkillDescriptor> load() {
        if (!Files.isDirectory(skillsRoot)) {
            throw new SkillRepositoryException(
                    "技能来源 " + SOURCE_ID + " 的技能目录不存在: " + skillsRoot);
        }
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
        List<SkillDescriptor> descriptors = new ArrayList<>();
        for (Path manifest : manifests) {
            descriptors.add(descriptorOf(manifest));
        }
        return List.copyOf(descriptors);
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
        String skillId = manifest.getParent() == null
                ? manifest.getFileName().toString()
                : manifest.getParent().getFileName().toString();
        return new SkillDescriptor(
                skillId, name, description, stripFrontMatter(text), SOURCE_ID);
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
            values.put(trimmed.substring(0, separator).trim(),
                    trimmed.substring(separator + 1).trim());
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
}
