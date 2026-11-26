package io.github.itaudio.agentplatform.archetype;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Archetype 生成的工程 —— 端到端验证。
 *
 * <p><b>这是 8.1「生成结果 SHALL 可直接通过标准构建命令完成编译与测试」这条要求的
 * <b>自动化</b>证明</b>：真的生成一个工程，真的在里面跑一次 {@code mvn test}，
 * 真的断言编译与测试都通过。
 *
 * <p><b>为什么必须真的跑 Maven，不能只断言文件存在</b>：
 * 「文件都在」不等于「能构建」。模板里一个拼错的占位符、一个缺失的依赖、
 * 一段编译不过的骨架代码，都只有真跑一次构建才会暴露。
 * 前几批反复被打回的原因之一，正是「文档声称能跑、实际跑不通」。
 *
 * <p><b>为什么类名以 Test 结尾而不是 IT</b>：
 * surefire 的默认包含模式是 {@code *Test}，{@code *IT} 会被排除在
 * {@code mvn test} 之外 —— 而这条要求必须在**常规构建**里被验证，
 * 不能靠一个默认不跑的 profile 兜着。
 *
 * <p><b>串行执行</b>：本测试会启动 Maven 子进程，与主构建<b>不并发</b> ——
 * 并发跑 Maven 会互相删 {@code target/classes}，产生「包不存在」的假失败。
 */
class ArchetypeGeneratedProjectTest {

    /** 生成的工程的目标目录名。 */
    private static final String PROJECT_DIRECTORY = "demo-agent";

    /**
     * 生成工程的包名根 —— 也是它的 groupId。
     *
     * <p><b>为什么断言要从这里推导</b>：
     * 包名同时出现在三处 —— archetype 的生成参数、生成物的目录路径、
     * 生成物的 {@code package} 声明。
     * 三处各写一份字面量，改的时候漏掉任何一处，
     * 表现都是「测试红了但生产其实是对的」。
     */
    private static final String PACKAGE_ROOT = "io.github.itaudio.agent.it";

    /** Maven 子进程的超时时间（分钟）。 */
    private static final int TIMEOUT_MINUTES = 10;

    /**
     * 生成一个工程并跑一次标准构建命令。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标
     * @return 构建输出
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    private static String runMaven(Path workingDirectory, String... goals) throws IOException,
            InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(mavenExecutable());
        command.addAll(List.of(goals));
        command.add("-B");
        command.add("-T");
        command.add("1");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workingDirectory.toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();

        String output;
        try (var stream = process.getInputStream()) {
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        boolean finished = process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
            throw new IllegalStateException(
                    "Maven 构建超时（" + TIMEOUT_MINUTES + " 分钟）:\n" + output);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException(
                    "Maven 构建失败（退出码 " + process.exitValue() + "）:\n" + output);
        }
        return output;
    }

    /**
     * 返回 Maven 可执行文件的路径。
     *
     * <p><b>为什么不能只写 {@code "mvn"}</b>：
     * {@link ProcessBuilder} 在 Windows 上**不解析 PATHEXT** ——
     * 它找的是字面名为 {@code mvn} 的文件，而 Windows 上真正可执行的是
     * {@code mvn.cmd}。不显式给出完整路径就会抛「系统找不到指定的文件」。
     *
     * @return 可执行文件路径
     */
    private static String mavenExecutable() {
        String home = System.getProperty("maven.home");
        if (home != null && !home.isBlank()) {
            Path executable = Path.of(home, "bin", "mvn.cmd");
            if (Files.isRegularFile(executable)) {
                return executable.toAbsolutePath().toString();
            }
            Path unixExecutable = Path.of(home, "bin", "mvn");
            if (Files.isRegularFile(unixExecutable)) {
                return unixExecutable.toAbsolutePath().toString();
            }
        }
        // 回退：按 PATH 逐个目录找 mvn.cmd / mvn。
        String path = System.getenv("PATH");
        if (path != null) {
            for (String directory : path.split(java.io.File.pathSeparator)) {
                for (String name : List.of("mvn.cmd", "mvn", "mvn.bat")) {
                    Path candidate = Path.of(directory, name);
                    if (Files.isRegularFile(candidate)) {
                        return candidate.toAbsolutePath().toString();
                    }
                }
            }
        }
        return "mvn";
    }

    /**
     * 生成一个工程。
     *
     * @param generationDirectory 生成目录
     * @return 生成出的工程目录
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    private static Path generateProject(Path generationDirectory) throws IOException,
            InterruptedException {
        Files.createDirectories(generationDirectory);
        runMaven(
                generationDirectory,
                "archetype:generate",
                "-DarchetypeGroupId=io.github.itaudio.agentplatform",
                "-DarchetypeArtifactId=agent-platform-archetype",
                "-DarchetypeVersion=0.1.0-SNAPSHOT",
                "-DgroupId=" + PACKAGE_ROOT,
                "-DartifactId=" + PROJECT_DIRECTORY,
                "-Dversion=1.0.0-SNAPSHOT",
                "-DpackageName=" + PACKAGE_ROOT,
                "-DagentName=demo-agent",
                "-DagentId=demo-agent",
                "-DagentDescription=端到端验证用的演示智能体",
                "-DdefaultModel=qwen3-max");
        return generationDirectory.resolve(PROJECT_DIRECTORY);
    }

    @Test
    @DisplayName("生成的工程可直接通过标准构建命令完成编译与测试")
    void theGeneratedProjectBuildsAndTestsSuccessfully(@TempDir Path temp) throws Exception {
        Path project = generateProject(temp.resolve("generated"));

        String output = runMaven(project, "clean", "test");

        assertThat(output)
                .as("生成的工程必须真的跑起来测试（而不是「没有测试所以通过」）")
                .contains("Tests run:");
        assertThat(output).contains("BUILD SUCCESS");
    }

    @Test
    @DisplayName("生成的工程包含构建描述、定义文件、工具类骨架、应用配置与说明文件五项")
    void theGeneratedProjectContainsTheFiveRequiredArtifacts(@TempDir Path temp) throws Exception {
        Path project = generateProject(temp.resolve("generated"));

        assertThat(Files.isRegularFile(project.resolve("pom.xml")))
                .as("构建描述文件").isTrue();
        assertThat(Files.isRegularFile(project.resolve("README.md")))
                .as("说明文件").isTrue();
        assertThat(Files.isRegularFile(
                project.resolve("src/main/resources/agent.yaml")))
                .as("智能体定义文件").isTrue();
        assertThat(Files.isRegularFile(
                project.resolve("src/main/resources/application.yml")))
                .as("应用配置文件").isTrue();
        assertThat(Files.isRegularFile(
                project.resolve("src/main/java").resolve(PACKAGE_ROOT.replace('.', '/'))
                        .resolve("tools").resolve("AgentTools.java")))
                .as("业务工具类骨架")
                .isTrue();
    }

    @Test
    @DisplayName("生成的工程里包声明与目录一致（否则编译必然失败）")
    void theGeneratedPackageDeclarationMatchesItsDirectory(@TempDir Path temp) throws Exception {
        Path project = generateProject(temp.resolve("generated"));

        Path toolFile = project.resolve("src/main/java")
                .resolve(PACKAGE_ROOT.replace('.', '/'))
                .resolve("tools").resolve("AgentTools.java");
        assertThat(Files.isRegularFile(toolFile)).isTrue();

        String declaration = Files.readString(toolFile, StandardCharsets.UTF_8)
                .lines()
                .filter(line -> line.startsWith("package "))
                .findFirst()
                .orElseThrow();
        String declaredPackage = declaration
                .substring("package ".length())
                .replace(";", "")
                .trim();
        String expectedPackage = "io.github.itaudio.agent.it.tools";

        assertThat(declaredPackage)
                .as("包声明必须与目录路径一致 —— 不一致则生成的工程编译失败")
                .isEqualTo(expectedPackage);
        assertThat(toolFile.getParent().getFileName().toString())
                .as("目录的最后一节必须是包名的最后一段")
                .isEqualTo("tools");
    }

    @Test
    @DisplayName("生成的定义文件预置了能力开关（可仅通过改该文件调整能力）")
    void theGeneratedDefinitionPresetsCapabilitySwitches(@TempDir Path temp) throws Exception {
        Path project = generateProject(temp.resolve("generated"));

        String agentYaml = Files.readString(
                project.resolve("src/main/resources/agent.yaml"), StandardCharsets.UTF_8);

        assertThat(agentYaml).contains("capabilities:");
        assertThat(agentYaml).contains("- id: memory.shortterm");
        assertThat(agentYaml).contains("- id: permission");
    }

    @Test
    @DisplayName("生成的工程不含任何密钥明文（只写环境变量名）")
    void theGeneratedProjectCarriesNoPlaintextSecret(@TempDir Path temp) throws Exception {
        Path project = generateProject(temp.resolve("generated"));

        List<Path> files;
        try (var stream = Files.walk(project)) {
            files = stream.filter(Files::isRegularFile).toList();
        }

        for (Path file : files) {
            if (file.toString().contains("\\target\\")) {
                continue;
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            assertThat(content)
                    .as("%s 不得出现密钥明文形态", file.getFileName())
                    .doesNotContain("sk-")
                    .doesNotContain("Bearer ")
                    .doesNotContain("password:")
                    .doesNotContain("AKIA");
        }
    }
}
