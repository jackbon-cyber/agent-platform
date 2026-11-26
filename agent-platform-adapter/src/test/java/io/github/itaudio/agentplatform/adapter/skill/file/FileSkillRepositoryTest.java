package io.github.itaudio.agentplatform.adapter.skill.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 文件目录技能来源的行为守护（5.13）。
 *
 * <p><b>为什么用文件目录而非真实 Git 仓库</b>（环境约束）：
 * 内网 CI 环境不保证有 git 凭据与可达仓库；
 * 而本批要验证的契约是「技能以带名称与描述的资源形式加载」——
 * 那一层与来源实现无关，故用<b>无外部依赖</b>的目录来源验证。
 * Git 来源的<b>命令构造</b>另有专门的测试守护。
 */
class FileSkillRepositoryTest {

    @Test
    @DisplayName("5.13 技能以带名称与描述的资源形式加载")
    void skillsAreLoadedWithNameAndDescription(@TempDir Path root) throws IOException {
        writeSkill(root, "data-analysis", "数据分析", "对结构化数据做汇总与绘图", "正文一");
        writeSkill(root, "report", "报告生成", "把分析结果排版为报告", "正文二");

        SkillRepository repository = new FileSkillRepository(root);
        List<SkillDescriptor> skills = repository.load();

        assertThat(skills).hasSize(2);
        assertThat(skills)
                .as("每个技能具备名称与描述")
                .allSatisfy(descriptor -> {
                    assertThat(descriptor.name()).isNotBlank();
                    assertThat(descriptor.description()).isNotBlank();
                });
        assertThat(skills)
                .extracting(SkillDescriptor::id)
                .containsExactly("data-analysis", "report");
        assertThat(skills)
                .extracting(SkillDescriptor::name)
                .containsExactly("数据分析", "报告生成");
        assertThat(skills)
                .as("技能保留来源标识")
                .extracting(SkillDescriptor::source)
                .containsOnly(FileSkillRepository.SOURCE_ID);
    }

    @Test
    @DisplayName("5.13 技能正文与头部分离 —— 正文不含 front matter")
    void skillContentExcludesTheFrontMatter(@TempDir Path root) throws IOException {
        writeSkill(root, "s-1", "技能一", "描述一", "真正的技能正文");

        SkillDescriptor descriptor = new FileSkillRepository(root).load().get(0);

        assertThat(descriptor.content())
                .contains("真正的技能正文")
                .doesNotContain("name:")
                .doesNotContain("description:");
    }

    @Test
    @DisplayName("5.13 缺少名称的技能清单加载失败并给出可定位原因，不静默跳过")
    void manifestWithoutNameFailsLoudly(@TempDir Path root) throws IOException {
        Path skillDir = Files.createDirectories(root.resolve("broken"));
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                "---\ndescription: 只有描述\n---\n正文",
                StandardCharsets.UTF_8);

        SkillRepository repository = new FileSkillRepository(root);

        assertThatThrownBy(repository::load)
                .as("缺少名称 → 加载失败并指明是哪个清单")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("name")
                .hasMessageContaining("broken");
    }

    @Test
    @DisplayName("5.13 缺少描述的技能清单加载失败并给出可定位原因，不静默跳过")
    void manifestWithoutDescriptionFailsLoudly(@TempDir Path root) throws IOException {
        Path skillDir = Files.createDirectories(root.resolve("broken"));
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                "---\nname: 只有名称\n---\n正文",
                StandardCharsets.UTF_8);

        SkillRepository repository = new FileSkillRepository(root);

        assertThatThrownBy(repository::load)
                .as("缺少描述 → 加载失败并指明是哪个清单")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("description")
                .hasMessageContaining("broken");
    }

    @Test
    @DisplayName("5.13 技能目录不存在时加载失败并给出可定位原因")
    void missingDirectoryFailsLoudly(@TempDir Path root) {
        SkillRepository repository = new FileSkillRepository(root.resolve("not-there"));

        assertThatThrownBy(repository::load)
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("not-there");
    }

    @Test
    @DisplayName("5.13 空目录加载出空列表 —— 没有技能不是错误")
    void emptyDirectoryYieldsEmptyList(@TempDir Path root) {
        assertThat(new FileSkillRepository(root).load()).isEmpty();
    }

    /**
     * 写一个技能清单。
     *
     * @param root        技能根目录
     * @param id          技能标识（目录名）
     * @param name        技能名称
     * @param description 技能描述
     * @param body        技能正文
     * @throws IOException 写入失败时抛出
     */
    private static void writeSkill(
            Path root, String id, String name, String description, String body) throws IOException {
        Path skillDir = Files.createDirectories(root.resolve(id));
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                "---\nname: " + name + "\ndescription: " + description + "\n---\n" + body,
                StandardCharsets.UTF_8);
    }
}
