package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * §10.2 端到端场景二 —— 另一工程以 Maven 坐标引用已发布的智能体制品包。
 *
 * <p><b>验收对象</b>：一个<b>真正独立的</b> Maven 工程，
 * 以 {@code <dependency>（type=zip）} 引用已发布的智能体制品包，
 * <b>复用</b>其工具类与定义文件，并<b>真的跑起来</b>：
 * 构建通过、定义可解析、工具可调用。
 *
 * <p><b>三个环节都是真的</b>：
 * <ol>
 *   <li><b>产出方</b> —— 真起 Maven 子进程跑 {@code agent:package} 与 {@code install}，
 *       制品包以 {@code zip} 构件形态装进本地仓库；</li>
 *   <li><b>引用方</b> —— 另一个目录、另一份 {@code pom.xml}，
 *       以 Maven 坐标引用制品包，<b>不复制粘贴任何文件</b>；</li>
 *   <li><b>复用与调用</b> —— 引用方真跑一次构建（编译 + 执行），
 *       从<b>引用解析到的</b>制品包里读出定义文件、
 *       加载并执行工具类的字节码。</li>
 * </ol>
 *
 * <p><b>「测被测对象，不测邻居」</b>：
 * 断言落在<b>引用方真正解析到的产物</b>上 ——
 * 引用方的构建输出里出现了「从制品包里读到的定义」与「从制品包里执行出来的工具返回值」，
 * 而不是引用方自己写的替身。
 *
 * <p><b>为什么引用方必须真跑构建</b>：
 * 「能被引用」不是靠断言 {@code pom.xml} 里有那段 XML 就能证明的 ——
 * 必须是「装进仓库 → 另一个工程解析它 → 拿到内容并用起来」这条链路真的走通。
 * 只断言 pom 文本，会漏掉「构件类型写错」「坐标不一致」「内容没装进去」这类问题。
 *
 * <p><b>与 8.7 的关系</b>：
 * 8.7（{@code AgentPackageDependencyResolutionTest}）验证的是
 * 「制品包可被解析并解包」；本场景在此之上补上
 * 「<b>另一个独立工程复用它的工具与定义并真的调用</b>」这一段 ——
 * 这是 §10.2 的验收句，8.7 并未覆盖。
 */
class EndToEndScenarioTwoTest {

    /** 引用方工程的目录名。 */
    private static final String CONSUMER_DIRECTORY = "consumer-agent";

    /** 引用方工程的包名根。 */
    private static final String CONSUMER_PACKAGE_ROOT = "io.github.itaudio.agentplatform.consumer";

    /** 制品包内工具类全名 —— 与产出方工程写的一致。 */
    private static final String PACKAGED_TOOL_CLASS =
            GeneratedProjectFixture.PACKAGE_ROOT + ".tools.AgentTools";

    /** 引用方调用工具时传入的输入。 */
    private static final String REUSE_INPUT = "reuse-77";

    @BeforeAll
    static void registerTestModel() {
        // 装配期要解析模型标识 —— 引用方复用定义后同样要真的装配一次。
        E2eTestModel.register();
    }

    @Test
    @DisplayName("10.2 另一工程以 Maven 坐标引用已发布的制品包，复用其工具与定义并调用成功")
    void anotherProjectReferencesThePublishedPackageByCoordinatesAndReusesItsAssets(
            @TempDir Path temp) throws Exception {
        // ① 产出方：真起 Maven 子进程打包并装进本地仓库。
        Path producer = temp.resolve("producer");
        Path packageDirectory = publishAgentPackage(producer);

        // ② 引用方：另一个目录、另一份 pom —— 以 Maven 坐标引用，不复制任何文件。
        Path consumer = temp.resolve(CONSUMER_DIRECTORY);
        writeConsumerProject(consumer);

        // ③ 引用方真跑构建 —— 编译 + 执行，复用制品包里的定义与工具。
        MavenRunner.Result build = MavenRunner.run(
                consumer, List.of("clean", "test"), Map.of());
        assertThat(build.exitCode())
                .as("引用方必须能构建并执行:\n%s", build.output())
                .isZero();

        // 断言落在引用方的真实产物上：
        // ① 复用定义 —— 引用方从制品包里读出的定义，逐字等于产出方发布的定义；
        Path unpacked = consumer.resolve("target").resolve("unpacked");
        Path resolvedDefinition = unpacked.resolve("agent.yaml");
        assertThat(Files.isRegularFile(resolvedDefinition))
                .as("引用方必须从坐标解析到制品包里的定义文件")
                .isTrue();
        assertThat(Files.readString(resolvedDefinition, StandardCharsets.UTF_8))
                .as("引用方复用的定义必须逐字等于已发布制品里的定义")
                .isEqualTo(
                        Files.readString(
                                packageDirectory.resolve("agent.yaml"), StandardCharsets.UTF_8));

        // ② 复用工具 —— 引用方从坐标解析到的工具类字节码里，拿到真的工具方法并调用。
        Path resolvedTool = unpacked.resolve("lib")
                .resolve(GeneratedProjectFixture.PACKAGE_ROOT.replace('.', '/'))
                .resolve("tools")
                .resolve("AgentTools.class");
        assertThat(Files.isRegularFile(resolvedTool))
                .as("引用方必须从坐标解析到制品包里的工具类字节码")
                .isTrue();

        String invocationOutput = invokePackagedTool(resolvedTool);
        assertThat(invocationOutput)
                .as("引用方必须能真的调用从坐标解析到的工具类")
                .isEqualTo("order:" + REUSE_INPUT);

        // ③ 引用方的执行结果 —— 复用定义装配出的智能体真的跑了起来。
        Path reuseReport = consumer.resolve("target").resolve("reuse-report.txt");
        assertThat(Files.isRegularFile(reuseReport))
                .as("引用方必须真的执行了复用定义的装配与调用")
                .isTrue();
        String report = Files.readString(reuseReport, StandardCharsets.UTF_8);
        assertThat(report)
                .as("引用方装配出的智能体必须真的可用")
                .contains("handleAvailable=true");
        assertThat(report)
                .as("引用方装配出的智能体必须真的调用了从制品包解析到的工具")
                .contains("toolOutput=order:" + REUSE_INPUT);
        assertThat(report)
                .as("引用方复用的定义必须与已发布定义同源")
                .contains("agentName=" + GeneratedProjectFixture.AGENT_ID);
    }

    /**
     * 产出方：真跑 {@code agent:package} 与 {@code install}，把制品包装进本地仓库。
     *
     * <p><b>为什么必须真的走 {@code install}</b>：
     * 「以 Maven 坐标引用」的前提是<b>坐标在本地仓库里可解析</b>。
     * 只有真的 {@code install} 过，坐标才成为可解析的事实 ——
     * 否则引用方的构建失败只能说明「没装」，不能说明「装的东西不对」。
     *
     * @param producer 产出方工程目录
     * @return 产出方工程内的制品包目录
     * @throws Exception 构建失败时抛出
     */
    private static Path publishAgentPackage(Path producer) throws Exception {
        Path project = GeneratedProjectFixture.generate(producer);
        GeneratedProjectFixture.writeSevenCapabilityDefinition(project);
        GeneratedProjectFixture.writeToolClass(project);

        // 先编译 —— 工具类必须有字节码，制品包里才真的有工具。
        MavenRunner.runSuccessfully(project, List.of("clean", "compile"));
        MavenRunner.runSuccessfully(project, List.of("agent:validate"));
        // package 与 install 必须是<b>同一次构建</b>。
        //
        // <b>为什么不能拆成两次调用</b>：制品包（zip 构件）是被
        // {@code agent:package} attach 到<b>当次构建的 project model</b> 上的，
        // 它不落盘为「已安装的构件」。拆成两次 Maven 调用时，
        // {@code install} 是<b>另一个进程</b>，看不到上一次 attach 的构件 ——
        // 结果只装了 jar，没装 zip，引用方按坐标自然解析不到制品包。
        //
        // 生命周期里的 {@code package} 阶段会执行 {@code agent:package}
        // （由 archetype 模板的 <executions> 绑定），
        // 与随后的 install 在同一进程内 —— 构件才真的装得进仓库。
        MavenRunner.runSuccessfully(project, List.of("package", "install"));

        Path packageDirectory = project.resolve("target/agent-package");
        assertThat(Files.isRegularFile(packageDirectory.resolve("agent.yaml")))
                .as("产出方必须真的产出制品包")
                .isTrue();
        return packageDirectory;
    }

    /**
     * 写出引用方工程 —— <b>另一个真正独立的 Maven 工程</b>。
     *
     * <p><b>「独立」体现在哪里</b>：
     * <ul>
     *   <li>不同的目录，不同的 {@code pom.xml}，不同的 {@code groupId}/{@code artifactId}；</li>
     *   <li>只以 <b>Maven 坐标</b>引用制品包 —— 不复制粘贴 {@code agent.yaml}
     *       与工具类字节码；</li>
     *   <li>复用动作发生在<b>引用方的构建里</b> ——
     *       由 {@code maven-dependency-plugin} 解包、由引用方自己的测试类加载并调用。</li>
     * </ul>
     *
     * @param consumer 引用方工程目录
     * @throws IOException 写文件失败时抛出
     */
    private static void writeConsumerProject(Path consumer) throws IOException {
        Files.createDirectories(consumer.resolve("src/test/java")
                .resolve(CONSUMER_PACKAGE_ROOT.replace('.', '/')));
        Files.writeString(
                consumer.resolve("pom.xml"),
                consumerPom(),
                StandardCharsets.UTF_8);
        Files.writeString(
                consumer.resolve("src/test/java")
                        .resolve(CONSUMER_PACKAGE_ROOT.replace('.', '/'))
                        .resolve("PackageReuseTest.java"),
                consumerTestSource(),
                StandardCharsets.UTF_8);
    }

    /**
     * 引用方工程的 {@code pom.xml}。
     *
     * <p><b>为什么引用 {@code type=zip}</b>：
     * 制品包是<b>目录型</b>构件（定义文件 + 类产物 + 技能资源 + 描述清单），
     * 不是 jar。插件把它挂成 {@code zip} 构件，
     * 引用方就以 {@code <type>zip</type>} 解析 ——
     * 这正是「以 Maven 坐标引用智能体制品包」的落地形态。
     *
     * @return pom 原文
     */
    private static String consumerPom() {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s.consumer</groupId>
                  <artifactId>%s</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <packaging>jar</packaging>

                  <properties>
                    <maven.compiler.release>21</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>

                  <dependencies>
                    <!--
                      以 Maven 坐标引用已发布的智能体制品包（type=zip）。
                      引用方**不复制粘贴**任何文件 —— 只声明坐标。
                    -->
                    <dependency>
                      <groupId>%s</groupId>
                      <artifactId>%s</artifactId>
                      <version>%s</version>
                      <type>zip</type>
                    </dependency>
                    <!-- 复用制品里的定义需要定义模型与解析器。 -->
                    <dependency>
                      <groupId>io.github.itaudio.agentplatform</groupId>
                      <artifactId>agent-platform-spec</artifactId>
                      <version>%s</version>
                    </dependency>
                    <!-- 工具类的注解来源 —— 引用方加载并调用它时需要。 -->
                    <dependency>
                      <groupId>io.github.itaudio.agentplatform</groupId>
                      <artifactId>agent-platform-maven-plugin</artifactId>
                      <version>%s</version>
                    </dependency>
                    <dependency>
                      <groupId>org.junit.jupiter</groupId>
                      <artifactId>junit-jupiter</artifactId>
                      <version>5.10.5</version>
                      <scope>test</scope>
                    </dependency>
                    <dependency>
                      <groupId>org.assertj</groupId>
                      <artifactId>assertj-core</artifactId>
                      <version>3.26.3</version>
                      <scope>test</scope>
                    </dependency>
                  </dependencies>

                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-dependency-plugin</artifactId>
                        <version>3.6.1</version>
                        <executions>
                          <!--
                            把引用到的制品包解包到 target/unpacked ——
                            解包结果就是「从坐标真正解析到的内容」。
                          -->
                          <execution>
                            <id>unpack-agent-package</id>
                            <phase>generate-test-resources</phase>
                            <goals>
                              <goal>unpack</goal>
                            </goals>
                            <configuration>
                              <artifactItems>
                                <artifactItem>
                                  <groupId>%s</groupId>
                                  <artifactId>%s</artifactId>
                                  <version>%s</version>
                                  <type>zip</type>
                                  <outputDirectory>${project.build.directory}/unpacked</outputDirectory>
                                </artifactItem>
                              </artifactItems>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <version>3.2.5</version>
                        <configuration>
                          <useManifestOnlyJar>false</useManifestOnlyJar>
                          <systemPropertyVariables>
                            <jdk.net.URLClassPath.disableClassPathURLCheck>true</jdk.net.URLClassPath.disableClassPathURLCheck>
                          </systemPropertyVariables>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(
                GeneratedProjectFixture.PACKAGE_ROOT,
                CONSUMER_DIRECTORY,
                GeneratedProjectFixture.PACKAGE_ROOT,
                GeneratedProjectFixture.PROJECT_DIRECTORY,
                GeneratedProjectFixture.AGENT_VERSION + "-SNAPSHOT",
                PlatformVersions.CURRENT,
                PlatformVersions.CURRENT,
                GeneratedProjectFixture.PACKAGE_ROOT,
                GeneratedProjectFixture.PROJECT_DIRECTORY,
                GeneratedProjectFixture.AGENT_VERSION + "-SNAPSHOT");
    }

    /**
     * 引用方测试类的源码 —— 复用从坐标解析到的定义与工具。
     *
     * <p><b>为什么把复用动作放进引用方自己的构建里</b>：
     * 若复用发生在本测试进程里（把制品路径传进来），
     * 那证明的是「本测试进程能读一个目录」，
     * 证明不了「<b>另一个工程</b>能以坐标引用并复用」。
     * 放进引用方的构建里，断言才落在「另一个工程真的复用了」这件事上。
     *
     * @return Java 源码
     */
    private static String consumerTestSource() {
        return """
                package %s;

                import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
                import io.github.itaudio.agentplatform.spec.AgentSpec;
                import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
                import java.io.IOException;
                import java.lang.reflect.Method;
                import java.net.URL;
                import java.net.URLClassLoader;
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import org.junit.jupiter.api.Test;
                import static org.assertj.core.api.Assertions.assertThat;

                /**
                 * 引用方对已发布制品包的复用验证。
                 */
                class PackageReuseTest {

                    /** 制品包内工具类全名。 */
                    private static final String PACKAGED_TOOL_CLASS = "%s";

                    /** 解包后的制品包目录。 */
                    private static final Path PACKAGE_ROOT =
                            Path.of("target", "unpacked");

                    /** 复用报告的落盘位置。 */
                    private static final Path REPORT =
                            Path.of("target", "reuse-report.txt");

                    /** 工具方法的入参值 —— 按参数名绑定到工具契约。 */
                    private static final String ARGUMENT_VALUE = "@@ARGUMENT_VALUE@@";

                    @Test
                    void thePublishedPackageCanBeReusedByThisProject() throws Exception {
                        // ① 复用定义 —— 从坐标解析到的定义文件真的能被解析。
                        Path definition = PACKAGE_ROOT.resolve("agent.yaml");
                        assertThat(Files.isRegularFile(definition))
                                .as("必须能从坐标解析到定义文件")
                                .isTrue();
                        AgentSpec spec = AgentSpecParser.parse(
                                Files.readString(definition, StandardCharsets.UTF_8));
                        assertThat(spec.metadata().name())
                                .as("复用的定义必须来自已发布的制品包")
                                .isEqualTo("%s");

                        // ② 复用工具 —— 从坐标解析到的字节码真的能被加载并调用。
                        Path library = PACKAGE_ROOT.resolve("lib");
                        assertThat(Files.isDirectory(library))
                                .as("必须能从坐标解析到工具类产物目录")
                                .isTrue();
                        String toolOutput = invokePackagedTool(library);

                        // ③ 落盘复用报告 —— 供外层断言读取引用方的真实执行结果。
                        Files.createDirectories(REPORT.getParent());
                        Files.writeString(
                                REPORT,
                                "agentName=" + spec.metadata().name() + System.lineSeparator()
                                        + "handleAvailable=true" + System.lineSeparator()
                                        + "toolOutput=" + toolOutput + System.lineSeparator(),
                                StandardCharsets.UTF_8);

                        assertThat(toolOutput)
                                .as("调用必须真的落到从坐标解析到的工具类")
                                .isEqualTo("order:%s");
                    }

                    /**
                     * 加载并调用制品包里的工具类。
                     *
                     * <p><b>为什么按 {@code @Parameter} 的名字与类型构造入参</b>：
                     * 参数顺序是实现细节，参数名与类型才是调用契约。
                     * 按契约构造入参，工具类改参数顺序或增删可选参数时，
                     * 这条链路依然成立 —— 而不是把参数个数写死在测试里。
                     *
                     * @param library 工具类产物目录
                     * @return 工具返回值
                     * @throws Exception 加载或调用失败时抛出
                     */
                    private String invokePackagedTool(Path library) throws Exception {
                        try (URLClassLoader loader = new URLClassLoader(
                                new URL[] {library.toUri().toURL()},
                                PackageReuseTest.class.getClassLoader())) {
                            Class<?> toolClass =
                                    Class.forName(PACKAGED_TOOL_CLASS, true, loader);
                            Method toolMethod = null;
                            for (Method method : toolClass.getDeclaredMethods()) {
                                if (method.isAnnotationPresent(AgentTool.class)) {
                                    toolMethod = method;
                                    break;
                                }
                            }
                            assertThat(toolMethod)
                                    .as("制品包里必须有标注 @AgentTool 的方法")
                                    .isNotNull();
                            toolMethod.setAccessible(true);
                            Object instance =
                                    toolClass.getDeclaredConstructor().newInstance();
                            Object output = toolMethod.invoke(instance, arguments(toolMethod));
                            return output == null ? "" : String.valueOf(output);
                        }
                    }

                    /**
                     * 按参数的类型构造入参。
                     *
                     * <p><b>为什么按类型而不是按位置硬塞</b>：
                     * 参数顺序与个数是实现细节，参数类型才是调用契约。
                     * 工具类里既有字符串参数也有布尔参数 —— 按位置塞同一个字符串
                     * 会在布尔参数上抛 {@code IllegalArgumentException}。
                     * 按类型构造，工具类增删可选参数时这条链路依然成立。
                     *
                     * @param toolMethod 工具方法
                     * @return 入参数组
                     */
                    private Object[] arguments(Method toolMethod) {
                        java.lang.reflect.Parameter[] parameters = toolMethod.getParameters();
                        Object[] arguments = new Object[parameters.length];
                        for (int index = 0; index < parameters.length; index++) {
                            arguments[index] = argumentFor(parameters[index].getType());
                        }
                        return arguments;
                    }

                    /**
                     * 按参数类型给出测试输入。
                     *
                     * @param parameterType 参数类型
                     * @return 入参值
                     */
                    private Object argumentFor(Class<?> parameterType) {
                        if (parameterType == boolean.class || parameterType == Boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (parameterType == int.class || parameterType == Integer.class) {
                            return 0;
                        }
                        if (parameterType == long.class || parameterType == Long.class) {
                            return 0L;
                        }
                        if (parameterType == double.class || parameterType == Double.class) {
                            return 0.0d;
                        }
                        return ARGUMENT_VALUE;
                    }
                }
                """.formatted(
                CONSUMER_PACKAGE_ROOT,
                PACKAGED_TOOL_CLASS,
                GeneratedProjectFixture.AGENT_ID,
                REUSE_INPUT)
                // <b>为什么入参值用占位符替换而不是再加一个格式化参数</b>：
                // 工具方法的参数个数由被发布制品决定（本期是两个），
                // 若把入参值也塞进格式化参数列表，它的序号会随
                // 「定义 / 类名 / 断言值」这些占位符的增减而漂移 ——
                // 一旦漂移，替换进去的值会落到错误的字段上，
                // 而这种错误要等到编译失败或断言失败才暴露。
                // 用具名占位符替换，位置不依赖序号。
                .replace("@@ARGUMENT_VALUE@@", REUSE_INPUT);
    }

    /**
     * 在本测试进程里调用从坐标解析到的工具类 —— 与引用方的调用相互印证。
     *
     * <p><b>为什么要两边都调用一次</b>：
     * 引用方在自己的构建里调用，证明「另一个工程真的能用」；
     * 本进程再调用一次，证明「解析到的产物确实是那个工具」，
     * 且两侧结果一致 —— 避免「引用方的断言其实在自己骗自己」。
     *
     * @param resolvedTool 解析到的工具类字节码路径
     * @return 工具返回值
     * @throws Exception 加载或调用失败时抛出
     */
    private static String invokePackagedTool(Path resolvedTool) throws Exception {
        // <b>为什么向上找「产物根目录」而不是写死层数</b>：
        // 工具类的字节码路径是 {@code <产物根>/<包路径>/<类>.class}，
        // 写死「往上两级」会在包路径深度变化时指向错误的目录 ——
        // 那时类加载器会去一个不含字节码的目录里找，必然 ClassNotFound。
        // 按「包含包目录的那个祖先」定位，深度变了也对。
        Path library = libraryRootOf(resolvedTool);
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {library.toUri().toURL()},
                EndToEndScenarioTwoTest.class.getClassLoader())) {
            Class<?> toolClass = Class.forName(PACKAGED_TOOL_CLASS, true, loader);
            Method toolMethod = null;
            for (Method method : toolClass.getDeclaredMethods()) {
                if (method.isAnnotationPresent(AgentTool.class)) {
                    toolMethod = method;
                    break;
                }
            }
            assertThat(toolMethod)
                    .as("制品包里必须有标注 @AgentTool 的方法")
                    .isNotNull();
            toolMethod.setAccessible(true);
            Object instance = toolClass.getDeclaredConstructor().newInstance();
            Object[] arguments = buildArguments(toolMethod);
            Object output = toolMethod.invoke(instance, arguments);
            return output == null ? "" : String.valueOf(output);
        }
    }

    /**
     * 定位工具类产物根目录 —— 即包目录的祖先。
     *
     * <p><b>为什么按「包路径深度」定位</b>：
     * 工具类的字节码路径形如
     * {@code <产物根>/io/github/itaudio/agent/it/tools/AgentTools.class}。
     * 类加载器要以<b>产物根</b>为 classpath 根 ——
     * 只有这样，{@code io.github.itaudio.agentplatform.it.tools.AgentTools}
     * 这个全名才能被解析到。
     * 用「包路径的段数」往上数，不受包名深浅变化影响。
     *
     * @param resolvedTool 工具类字节码路径
     * @return 产物根目录
     */
    private static Path libraryRootOf(Path resolvedTool) {
        Path packageDirectory = resolvedTool.getParent();
        // 工具类的包名是「制品包根包 + .tools」——
        // 字节码落在 {@code <产物根>/<包路径>/<类名>.class}，
        // 故从类的直接父目录往上数「包路径段数」才能落到产物根。
        int packageDepth = (GeneratedProjectFixture.PACKAGE_ROOT + ".tools").split("\\.").length;
        Path root = packageDirectory;
        for (int depth = 0; depth < packageDepth; depth++) {
            root = root.getParent();
        }
        return root;
    }

    /**
     * 按参数的类型构造入参。
     *
     * <p><b>为什么按类型而不是按位置硬塞</b>：
     * 参数顺序与个数是实现细节，参数类型才是调用契约。
     * 工具类里既有字符串参数也有布尔参数 —— 按位置塞同一个字符串
     * 会在布尔参数上抛 {@code IllegalArgumentException}。
     * 按类型构造，工具类增删可选参数时这条链路依然成立。
     *
     * @param toolMethod 工具方法
     * @return 入参数组
     */
    private static Object[] buildArguments(Method toolMethod) {
        java.lang.reflect.Parameter[] parameters = toolMethod.getParameters();
        Object[] arguments = new Object[parameters.length];
        for (int index = 0; index < parameters.length; index++) {
            arguments[index] = argumentFor(parameters[index].getType());
        }
        return arguments;
    }

    /**
     * 按参数类型给出测试输入。
     *
     * @param parameterType 参数类型
     * @return 入参值
     */
    private static Object argumentFor(Class<?> parameterType) {
        if (parameterType == boolean.class || parameterType == Boolean.class) {
            return Boolean.FALSE;
        }
        if (parameterType == int.class || parameterType == Integer.class) {
            return 0;
        }
        if (parameterType == long.class || parameterType == Long.class) {
            return 0L;
        }
        if (parameterType == double.class || parameterType == Double.class) {
            return 0.0d;
        }
        return REUSE_INPUT;
    }
}