package io.github.itaudio.agentplatform.plugin;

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
 * 制品包被其它工程以 {@code <dependency>} 引用并解析 —— tasks.md 8.7。
 *
 * <p><b>验证什么</b>：
 * <ol>
 *   <li>智能体制品包能被装进本地仓库，成为<b>可解析的构件</b>；</li>
 *   <li>另一个工程用 {@code <dependency>}（{@code type=zip}）引用它，
 *       <b>无需复制粘贴任何文件</b>；</li>
 *   <li>引用方构建<b>通过</b>，并且真的<b>解析取得</b>了工具类与定义文件。</li>
 * </ol>
 *
 * <p><b>为什么必须真的起两个 Maven 进程</b>：
 * 「能被引用」不是靠断言 pom 里有那段 XML 就能证明的 ——
 * 必须是「装进仓库 → 另一个工程解析它 → 拿到内容」这条链路真的走通。
 * 只断言 pom 文本，会漏掉「构件类型写错」「坐标不一致」「内容没装进去」这类问题。
 */
class AgentPackageDependencyResolutionTest {

    /** Maven 子进程的超时时间（分钟）。 */
    private static final int TIMEOUT_MINUTES = 10;

    /**
     * 运行 Maven 并返回输出。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标
     * @return {@code exitCode} 与 {@code output}
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    private static Result runMaven(Path workingDirectory, String... goals) throws IOException,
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
            throw new IllegalStateException("Maven 构建超时:\n" + output);
        }
        return new Result(process.exitValue(), output);
    }

    /**
     * Maven 执行结果。
     *
     * @param exitCode 退出码
     * @param output 输出
     */
    private record Result(int exitCode, String output) {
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
     * 写出一个「产出智能体制品包」的工程。
     *
     * @param directory 工程目录
     * @param groupId 组织标识
     * @param artifactId 制品标识
     * @param version 版本
     * @param packageName 包名
     * @throws IOException 写文件失败时抛出
     */
    private static void writeProducerProject(
            Path directory, String groupId, String artifactId, String version, String packageName)
            throws IOException {
        Files.createDirectories(directory.resolve("src/main/java"));
        Files.createDirectories(directory.resolve("src/main/resources"));

        String pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                  <packaging>jar</packaging>

                  <properties>
                    <maven.compiler.release>21</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>

                  <dependencies>
                    <dependency>
                      <groupId>io.github.itaudio.agentplatform</groupId>
                      <artifactId>agent-platform-maven-plugin</artifactId>
                      <version>0.1.0-SNAPSHOT</version>
                      <scope>provided</scope>
                    </dependency>
                    <dependency>
                      <groupId>io.github.itaudio.agentplatform</groupId>
                      <artifactId>agent-platform-spec</artifactId>
                      <version>0.1.0-SNAPSHOT</version>
                    </dependency>
                  </dependencies>

                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <version>3.13.0</version>
                      </plugin>
                      <plugin>
                        <groupId>io.github.itaudio.agentplatform</groupId>
                        <artifactId>agent-platform-maven-plugin</artifactId>
                        <version>0.1.0-SNAPSHOT</version>
                        <configuration>
                          <specFile>src/main/resources/agent.yaml</specFile>
                        </configuration>
                        <executions>
                          <execution>
                            <goals>
                              <goal>package</goal>
                            </goals>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(groupId, artifactId, version);
        Files.writeString(directory.resolve("pom.xml"), pom, StandardCharsets.UTF_8);

        String agentYaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: producer-agent
                  version: 1.0.0
                model:
                  provider: openai
                  model: qwen3-max
                capabilities:
                  - id: memory.shortterm
                  - id: permission
                """;
        Files.writeString(
                directory.resolve("src/main/resources/agent.yaml"), agentYaml, StandardCharsets.UTF_8);

        String toolSource = """
                package %s;

                import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
                import io.github.itaudio.agentplatform.plugin.tool.Parameter;
                import io.github.itaudio.agentplatform.plugin.tool.ParameterTypes;

                public class ProducerTools {

                    @AgentTool(description = "查询订单")
                    public String query(
                            @Parameter(name = "id", type = ParameterTypes.STRING) String id) {
                        return "order:" + id;
                    }
                }
                """.formatted(packageName);
        Path toolFile = directory.resolve("src/main/java").resolve(
                packageName.replace('.', '/')).resolve("ProducerTools.java");
        Files.createDirectories(toolFile.getParent());
        Files.writeString(toolFile, toolSource, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("制品包被其它工程以 <dependency> 引用并解析取得工具类与定义")
    void thePackageIsResolvableAsADependencyByAnotherProject(@TempDir Path temp) throws Exception {
        String groupId = "io.github.itaudio.agentplatform.resolution";
        String artifactId = "resolvable-agent";
        String version = "1.0.0-SNAPSHOT";
        String packageName = "io.github.itaudio.agentplatform.resolution.tools";

        // ① 产出制品包并装进本地仓库。
        Path producer = temp.resolve("producer");
        writeProducerProject(producer, groupId, artifactId, version, packageName);

        Result packageRun = runMaven(producer, "clean", "package", "install");
        assertThat(packageRun.exitCode())
                .as("产出制品包的工程必须构建通过:\n%s", packageRun.output())
                .isZero();

        // ② 另一个工程以 <dependency> 引用它 —— 不复制粘贴任何文件。
        Path consumer = temp.resolve("consumer");
        Files.createDirectories(consumer.resolve("src/main/java"));
        String consumerPom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>io.github.itaudio.agentplatform.resolution</groupId>
                  <artifactId>consumer-agent</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <packaging>jar</packaging>

                  <properties>
                    <maven.compiler.release>21</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>

                  <dependencies>
                    <!-- 以 <dependency> 引用智能体制品包（type=zip） -->
                    <dependency>
                      <groupId>%s</groupId>
                      <artifactId>%s</artifactId>
                      <version>%s</version>
                      <type>zip</type>
                    </dependency>
                  </dependencies>

                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-dependency-plugin</artifactId>
                        <version>3.6.1</version>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(groupId, artifactId, version);
        Files.writeString(consumer.resolve("pom.xml"), consumerPom, StandardCharsets.UTF_8);

        // ③ 引用方构建通过，且真的解析到了制品包。
        Result consumerRun = runMaven(
                consumer,
                "org.apache.maven.plugins:maven-dependency-plugin:3.6.1:unpack",
                "-Dartifact=" + groupId + ":" + artifactId + ":" + version + ":zip",
                "-DoutputDirectory=target/unpacked",
                "-Dsilent=false");
        assertThat(consumerRun.exitCode())
                .as("引用方必须能解析并解包制品包:\n%s", consumerRun.output())
                .isZero();

        Path unpacked = consumer.resolve("target").resolve("unpacked");
        assertThat(Files.isRegularFile(unpacked.resolve("agent.yaml")))
                .as("引用方必须解析取得定义文件")
                .isTrue();
        assertThat(Files.walk(unpacked)
                .filter(Files::isRegularFile)
                .map(path -> path.getFileName().toString())
                .anyMatch(name -> name.equals("ProducerTools.class")))
                .as("引用方必须解析取得工具类编译产物")
                .isTrue();
        assertThat(Files.isRegularFile(unpacked.resolve("manifest.json")))
                .as("引用方必须解析取得描述清单")
                .isTrue();
    }
}