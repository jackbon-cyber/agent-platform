package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 制品包装配的测试 —— 包内容、校验值、失败路径无残留。
 */
class AgentPackageAssemblerTest {

    /**
     * 构造一份描述清单。
     *
     * @return 描述清单
     */
    private static AgentManifest sampleManifest() {
        return new AgentManifest(
                "v1",
                new AgentManifest.Coordinates(
                        "io.github.itaudio", "demo-agent", "1.0.0-SNAPSHOT", "jar"),
                "demo-agent",
                "1.0.0",
                List.of("memory.shortterm", "permission"),
                "2.0.4",
                List.of(new AgentManifest.DependencyRef(
                        "io.github.itaudio", "shared-tools", "0.2.0", "compile")),
                List.of("crm-primary"),
                "");
    }

    /**
     * 准备一份源目录：定义文件、工具类产物、技能资源。
     *
     * @param root 工作目录
     * @return 源文件、类目录、技能目录
     * @throws IOException 写文件失败时抛出
     */
    private static SourceFiles prepareSources(Path root) throws IOException {
        Files.createDirectories(root);
        Path spec = root.resolve("agent.yaml");
        Files.writeString(spec, "apiVersion: v1\nkind: Agent\n", StandardCharsets.UTF_8);

        Path classes = root.resolve("classes");
        Files.createDirectories(classes.resolve("com/example"));
        Files.writeString(
                classes.resolve("com/example/Tools.class"), "fake bytecode",
                StandardCharsets.UTF_8);

        Path skills = root.resolve("skills");
        Files.createDirectories(skills.resolve("refund-policy"));
        Files.writeString(
                skills.resolve("refund-policy/SKILL.md"), "# 退款政策",
                StandardCharsets.UTF_8);

        return new SourceFiles(spec, classes, skills);
    }

    /**
     * 源文件三元组。
     *
     * @param spec 定义文件
     * @param classes 类产物目录
     * @param skills 技能目录
     */
    private record SourceFiles(Path spec, Path classes, Path skills) {
    }

    @Test
    @DisplayName("制品包含定义文件、工具类产物、技能资源与描述清单")
    void thePackageContainsAllFourKindsOfContent(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        assertThat(Files.isRegularFile(target.resolve("agent.yaml"))).isTrue();
        assertThat(Files.isRegularFile(
                target.resolve("lib").resolve("com/example/Tools.class"))).isTrue();
        assertThat(Files.isRegularFile(
                target.resolve("skills").resolve("refund-policy/SKILL.md"))).isTrue();
        assertThat(Files.isRegularFile(target.resolve("manifest.json"))).isTrue();
    }

    @Test
    @DisplayName("包内文件清单按相对路径排序且包含全部条目")
    void packageEntriesAreSortedAndComplete(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        List<String> entries = AgentPackageAssembler.listEntries(target);
        assertThat(entries).containsExactly(
                "agent.yaml",
                "lib/com/example/Tools.class",
                "manifest.json",
                "skills/refund-policy/SKILL.md");
        assertThat(entries).isSorted();
    }

    @Test
    @DisplayName("内容校验值随内容变化而变化")
    void checksumChangesWithContent(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path first = temp.resolve("out1").resolve("agent-package");
        Path second = temp.resolve("out2").resolve("agent-package");

        AgentPackageAssembler.assemble(
                first, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        String before = AgentPackageAssembler.computeChecksum(first);

        // 改内容 → 校验值必须变。
        Files.writeString(
                first.resolve("skills").resolve("refund-policy/SKILL.md"),
                "# 退款政策（已修改）", StandardCharsets.UTF_8);
        String after = AgentPackageAssembler.computeChecksum(first);

        assertThat(after).isNotEqualTo(before);

        // 同样的内容 → 校验值必须一样（可复现）。
        AgentPackageAssembler.assemble(
                second, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        assertThat(AgentPackageAssembler.computeChecksum(second)).isEqualTo(before);
    }

    @Test
    @DisplayName("相同内容在不同目录下得到相同校验值（与文件系统遍历顺序无关）")
    void checksumIsReproducibleAcrossDirectories(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path first = temp.resolve("out1").resolve("agent-package");
        Path second = temp.resolve("out2").resolve("agent-package");

        AgentPackageAssembler.assemble(
                first, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        AgentPackageAssembler.assemble(
                second, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        assertThat(AgentPackageAssembler.computeChecksum(second))
                .isEqualTo(AgentPackageAssembler.computeChecksum(first));
    }

    @Test
    @DisplayName("组装失败时不留下半成品（失败路径无残留）")
    void failedAssemblyLeavesNoResidualArtifacts(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        // 用一个不存在的定义文件触发失败。
        Path absentSpec = temp.resolve("src").resolve("absent.yaml");

        assertThatThrownBy(() -> AgentPackageAssembler.assemble(
                target, absentSpec, sources.classes(), sources.skills(), sampleManifest()))
                .isInstanceOf(IOException.class);

        assertThat(Files.exists(target))
                .as("失败时不得产出目标目录")
                .isFalse();
        List<Path> leftovers;
        try (var stream = Files.list(temp.resolve("out"))) {
            leftovers = stream.toList();
        }
        assertThat(leftovers)
                .as("失败时不得留下临时目录")
                .isEmpty();
    }

    @Test
    @DisplayName("重复组装同一目标目录时旧内容被替换，不残留过期文件")
    void repeatedAssemblyReplacesTheOldContent(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        Files.writeString(target.resolve("stale.txt"), "旧内容", StandardCharsets.UTF_8);

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        assertThat(Files.exists(target.resolve("stale.txt")))
                .as("重新组装后不得残留上一次的过期文件")
                .isFalse();
        assertThat(Files.isRegularFile(target.resolve("agent.yaml"))).isTrue();
    }

    @Test
    @DisplayName("描述清单被写入包内且可读回")
    void theManifestIsWrittenIntoThePackage(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        String json = Files.readString(target.resolve("manifest.json"), StandardCharsets.UTF_8);
        AgentManifest restored = AgentManifestJson.read(json);

        assertThat(restored.coordinates().artifactId()).isEqualTo("demo-agent");
        assertThat(restored.capabilities()).containsExactly("memory.shortterm", "permission");
        assertThat(restored.agentscopeVersion()).isEqualTo("2.0.4");
        assertThat(restored.dependencies()).hasSize(1);
        assertThat(restored.integrations()).containsExactly("crm-primary");
    }

    @Test
    @DisplayName("内容校验值可复算（排除清单自身后，清单里记的值 == 事后复算的值）")
    void theRecordedChecksumIsReproducibleFromTheFinalPackage(@TempDir Path temp)
            throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        // 模拟 PackageMojo 的做法：先算校验值（排除清单自身），再写回清单。
        String checksum = AgentPackageAssembler.computeChecksum(
                target, AgentPackageAssembler.MANIFEST_ENTRY);
        AgentManifest withChecksum = new AgentManifest(
                "v1",
                new AgentManifest.Coordinates(
                        "io.github.itaudio", "demo-agent", "1.0.0-SNAPSHOT", "jar"),
                "demo-agent",
                "1.0.0",
                List.of("memory.shortterm", "permission"),
                "2.0.4",
                List.of(),
                List.of(),
                checksum);
        Files.writeString(
                target.resolve(AgentPackageAssembler.MANIFEST_ENTRY),
                AgentManifestJson.write(withChecksum),
                StandardCharsets.UTF_8);

        // 事后复算：必须得到与清单里记的**完全相同**的值。
        String recomputed = AgentPackageAssembler.computeChecksum(
                target, AgentPackageAssembler.MANIFEST_ENTRY);
        assertThat(recomputed)
                .as("清单里记的校验值必须能被复算得到 —— 否则它只是个装饰")
                .isEqualTo(checksum);

        // 清单里记的也确实是这个值。
        AgentManifest restored = AgentManifestJson.read(
                Files.readString(
                        target.resolve(AgentPackageAssembler.MANIFEST_ENTRY),
                        StandardCharsets.UTF_8));
        assertThat(restored.checksum()).isEqualTo(recomputed);
    }

    @Test
    @DisplayName("校验值不因清单自身的写入而改变（排除清单自身是必需的）")
    void theChecksumDoesNotDependOnTheManifestItself(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        String excludingManifest = AgentPackageAssembler.computeChecksum(
                target, AgentPackageAssembler.MANIFEST_ENTRY);
        String includingManifest = AgentPackageAssembler.computeChecksum(target);

        assertThat(excludingManifest)
                .as("排除清单与包含清单必须算出不同的值 —— 否则「排除」这个逻辑没生效")
                .isNotEqualTo(includingManifest);
    }

    @Test
    @DisplayName("目录可压成 zip 压缩包（安装与依赖引用需要的是文件）")
    void theDirectoryCanBeZipped(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");
        Path archive = temp.resolve("out").resolve("agent-package.zip");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        AgentPackageAssembler.zipDirectory(target, archive);

        assertThat(Files.isRegularFile(archive)).isTrue();

        List<String> entries = new ArrayList<>();
        try (var zip = new java.util.zip.ZipInputStream(Files.newInputStream(archive))) {
            var entry = zip.getNextEntry();
            while (entry != null) {
                entries.add(entry.getName());
                entry = zip.getNextEntry();
            }
        }
        assertThat(entries)
                .contains("agent.yaml", "manifest.json", "lib/com/example/Tools.class",
                        "skills/refund-policy/SKILL.md");
    }

    @Test
    @DisplayName("同样的内容压出同样的压缩包（时间戳固定，可复现）")
    void theZipArchiveIsReproducible(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path first = temp.resolve("out1").resolve("agent-package");
        Path second = temp.resolve("out2").resolve("agent-package");
        Path firstArchive = temp.resolve("out1").resolve("agent-package.zip");
        Path secondArchive = temp.resolve("out2").resolve("agent-package.zip");

        AgentPackageAssembler.assemble(
                first, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        AgentPackageAssembler.assemble(
                second, sources.spec(), sources.classes(), sources.skills(), sampleManifest());
        AgentPackageAssembler.zipDirectory(first, firstArchive);
        AgentPackageAssembler.zipDirectory(second, secondArchive);

        assertThat(Files.readAllBytes(firstArchive))
                .as("同样的内容必须压出逐字节相同的包")
                .isEqualTo(Files.readAllBytes(secondArchive));
    }

    @Test
    @DisplayName("缺少技能目录时不报错（技能资源是可选的）")
    void missingSkillsDirectoryIsTolerated(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), null, sampleManifest());

        assertThat(Files.isRegularFile(target.resolve("agent.yaml"))).isTrue();
        assertThat(Files.exists(target.resolve("skills"))).isFalse();
    }

    @Test
    @DisplayName("压缩包不存在时不报错地被跳过之外的行为：压缩失败不留半成品")
    void failedZippingLeavesNoResidualArchive(@TempDir Path temp) throws IOException {
        SourceFiles sources = prepareSources(temp.resolve("src"));
        Path target = temp.resolve("out").resolve("agent-package");
        Path archive = temp.resolve("out").resolve("agent-package.zip");

        AgentPackageAssembler.assemble(
                target, sources.spec(), sources.classes(), sources.skills(), sampleManifest());

        // 目标是一个已存在的目录 —— 无法作为 zip 文件写入。
        Path invalidArchive = target;
        assertThatThrownBy(() -> AgentPackageAssembler.zipDirectory(target, invalidArchive))
                .isInstanceOf(IOException.class);

        assertThat(Files.isDirectory(invalidArchive))
                .as("压缩失败不得把包目录破坏掉")
                .isTrue();
    }
}
