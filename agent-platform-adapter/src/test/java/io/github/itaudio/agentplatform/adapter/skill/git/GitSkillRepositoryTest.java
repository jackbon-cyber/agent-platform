package io.github.itaudio.agentplatform.adapter.skill.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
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
 * 版本控制仓库技能来源的行为守护（5.13）。
 *
 * <p><b>断言命令构造而非真克隆</b>（环境约束）：
 * 内网 CI 不保证有 git 凭据与可达仓库；
 * 但「仓库地址真的落到 git 命令上」与「仓库不可达时真的失败」
 * 都是可以在<b>命令构造层</b>验证的 —— 那正是加载失败的落点。
 */
class GitSkillRepositoryTest {

    /** 记录命令的假调用器。 */
    private static final class RecordingRunner extends CommandLineRunner {

        /** 记录的命令列表。 */
        private final List<List<String>> commands = new ArrayList<>();

        /** 预设的执行结果。 */
        private CommandLineRunner.Result result = new CommandLineRunner.Result(0, "", false);

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            return result;
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            return result;
        }

        /** 返回最近一条命令。 */
        List<String> lastCommand() {
            return commands.get(commands.size() - 1);
        }
    }

    @Test
    @DisplayName("5.13 仓库地址真实落到 git clone 命令上")
    void repositoryUrlIsTranslatedIntoTheGitCloneCommand(@TempDir Path workDirectory) {
        RecordingRunner runner = new RecordingRunner();
        GitSkillRepository repository = new GitSkillRepository(
                runner, "https://git.example.com/team/skills.git", workDirectory);

        repository.load();

        assertThat(runner.commands)
                .as("必须调用 git clone")
                .anySatisfy(command -> {
                    assertThat(command).contains("clone");
                    assertThat(command).contains("https://git.example.com/team/skills.git");
                });
        assertThat(runner.commands.get(0))
                .as("工作副本目录落到命令上")
                .contains(workDirectory.toString());
    }

    @Test
    @DisplayName("5.13 仓库不可达时加载失败并给出可定位原因，不静默忽略")
    void unreachableRepositoryFailsLoudly(@TempDir Path workDirectory) {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new CommandLineRunner.Result(128, "fatal: repository not found", false);
        GitSkillRepository repository = new GitSkillRepository(
                runner, "https://git.example.com/team/missing.git", workDirectory);

        assertThatThrownBy(repository::load)
                .as("仓库不可达 → 加载失败并指明原因")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("missing.git")
                .hasMessageContaining("repository not found");
    }

    @Test
    @DisplayName("5.13 技能以带名称与描述的资源形式加载")
    void skillsAreLoadedWithNameAndDescription(@TempDir Path workDirectory) throws IOException {
        // 模拟一个已检出的工作副本 —— 含 .git 目录，避免触发 clone。
        Files.createDirectories(workDirectory.resolve(".git"));
        Path skillDir = Files.createDirectories(workDirectory.resolve("skills").resolve("data-analysis"));
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                "---\nname: 数据分析\ndescription: 对结构化数据做汇总\n---\n技能正文",
                StandardCharsets.UTF_8);

        RecordingRunner runner = new RecordingRunner();
        GitSkillRepository repository = new GitSkillRepository(
                runner, "https://git.example.com/team/skills.git", workDirectory);

        List<SkillDescriptor> skills = repository.load();

        assertThat(skills).hasSize(1);
        assertThat(skills.get(0).name()).isEqualTo("数据分析");
        assertThat(skills.get(0).description()).isEqualTo("对结构化数据做汇总");
        assertThat(skills.get(0).source()).isEqualTo(GitSkillRepository.SOURCE_ID);
        assertThat(skills.get(0).content())
                .contains("技能正文")
                .doesNotContain("name:");
    }

    @Test
    @DisplayName("5.13 缺少名称的技能清单加载失败并给出可定位原因，不静默跳过")
    void manifestWithoutNameFailsLoudly(@TempDir Path workDirectory) throws IOException {
        Files.createDirectories(workDirectory.resolve(".git"));
        Path skillDir = Files.createDirectories(workDirectory.resolve("skills").resolve("broken"));
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                "---\ndescription: 只有描述\n---\n正文",
                StandardCharsets.UTF_8);

        RecordingRunner runner = new RecordingRunner();
        GitSkillRepository repository = new GitSkillRepository(
                runner, "https://git.example.com/team/skills.git", workDirectory);

        assertThatThrownBy(repository::load)
                .as("缺少名称 → 加载失败并指明是哪个清单")
                .isInstanceOf(SkillRepository.SkillRepositoryException.class)
                .hasMessageContaining("name")
                .hasMessageContaining("broken");
    }

    @Test
    @DisplayName("5.13 工作副本已存在时执行 fetch 与 reset —— 更新而非重新克隆")
    void existingWorkCopyIsFetchedAndReset(@TempDir Path workDirectory) throws IOException {
        Files.createDirectories(workDirectory.resolve(".git"));

        RecordingRunner runner = new RecordingRunner();
        GitSkillRepository repository = new GitSkillRepository(
                runner, "https://git.example.com/team/skills.git", workDirectory);

        repository.load();

        assertThat(runner.commands)
                .as("工作副本已存在 → 拉取而非克隆")
                .anySatisfy(command -> assertThat(command).contains("fetch"))
                .anySatisfy(command -> assertThat(command).contains("reset"));
        assertThat(runner.commands)
                .as("已存在工作副本时不重复克隆")
                .noneSatisfy(command -> assertThat(command).contains("clone"));
    }
}
