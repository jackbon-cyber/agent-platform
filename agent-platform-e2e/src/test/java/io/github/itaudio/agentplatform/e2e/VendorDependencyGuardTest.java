package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 厂商 SDK 禁令的构建期强制验证 —— 对应 openspec tasks.md 1.3。
 *
 * <p><b>这条约束为什么必须由构建期强制，不能靠约定</b>：
 * 端口契约层的全部价值是「调用方只看契约」——
 * 一旦契约签名里出现某个厂商的客户端类型，
 * 「换一个实现不换调用方」当场变成空话，
 * 而且这种失效在编译期<b>不会报错</b>，只在换厂商那天炸。
 * 靠 code review 守不住，因为它「看起来能编译」。
 *
 * <p><b>为什么必须真的跑 Maven，而不是断言 pom 里有那段 XML</b>：
 * 断言 pom 文本只能证明「规则写下来了」，
 * 不能证明「规则真的会拦」——
 * 而 Enforcer 规则的实际行为有大量细节：
 * {@code searchTransitive} 取值决定查不查传递依赖、
 * {@code combine.self} 决定规则是否被父 pom 的同名规则覆盖、
 * {@code pluginManagement} 里的 execution 会不会泄漏到别的模块。
 * 这些都必须由一次<b>真实构建</b>来回答。
 * 本测试因此起 Maven 子进程，构造违规依赖，断言构建失败且输出含违规坐标。
 *
 * <p><b>为什么用 {@code system} 作用域构造违规依赖</b>：
 * {@code system} 作用域的依赖<b>不需要从仓库下载</b> ——
 * 测试因此完全离线可跑，不受网络与本地仓库状态影响。
 * 实测（Enforcer 3.4.1）：{@code system} 作用域依赖同样会被
 * {@code bannedDependencies} 规则命中。
 */
class VendorDependencyGuardTest {

    /** 契约层模块 —— 契约层必须零厂商依赖。 */
    private static final List<String> CONTRACT_MODULES =
            List.of("agent-platform-spi", "agent-platform-spec");

    /** 被禁的厂商坐标 —— 冒烟用例取 RocketMQ 客户端。 */
    private static final String VIOLATING_GROUP_ID = "org.apache.rocketmq";

    /** 被禁的厂商制品名。 */
    private static final String VIOLATING_ARTIFACT_ID = "rocketmq-client";

    /** 被禁的厂商制品版本。 */
    private static final String VIOLATING_VERSION = "5.3.1";

    /**
     * 契约层不得直接依赖厂商 SDK —— 违规依赖必须在构建期被拦下。
     *
     * @param tempDir 临时目录
     * @throws IOException 读写文件失败时抛出
     * @throws InterruptedException 等待子进程被中断时抛出
     */
    @Test
    @DisplayName("契约层引入厂商 SDK 时构建期失败并输出违规坐标")
    void vendorDependencyInContractLayerFailsTheBuild(
            @TempDir Path tempDir) throws IOException, InterruptedException {
        Path project = createViolatingProject(tempDir);

        MavenRunner.Result result = MavenRunner.run(project, List.of("validate"));

        assertThat(result.exitCode())
                .as("契约层引入厂商 SDK 必须让构建失败 —— 规则是构建期强制的，不是靠约定。"
                        + "Maven 输出:\n%s", result.output())
                .isNotZero();

        assertThat(result.output())
                .as("失败信息必须指出违规坐标 —— 否则违规者无从知道该改哪一条依赖。"
                        + "Maven 输出:\n%s", result.output())
                .contains(VIOLATING_GROUP_ID + ":" + VIOLATING_ARTIFACT_ID)
                .contains("banned");
    }

    /**
     * 契约层的干净依赖树必须能通过构建 —— 规则不能误杀合法依赖。
     *
     * <p><b>为什么这条必须单独测</b>：
     * 一条只会「拦人」的规则没有价值 ——
     * 如果它把 spi / spec 的正常构建也拦了，
     * 开发者只会把它关掉，于是约束名存实亡。
     * 这条用例守着「规则只在该拦的时候拦」。
     *
     * <p><b>为什么干净工程里也要带上合法依赖</b>：
     * 若干净工程一个依赖都没有，那么「清单写太宽」这种误杀
     * （例如把禁止坐标误写成 {@code *}）根本无从暴露 ——
     * 没有依赖可杀，规则自然通过。
     * 所以这里给干净工程加上一个<b>契约层本就允许</b>的依赖
     * （{@code snakeyaml}：spec 的 YAML 解析实现），
     * 让「误杀」这条路真正被走一遍。
     *
     * @param tempDir 临时目录
     * @throws IOException 读写文件失败时抛出
     * @throws InterruptedException 等待子进程被中断时抛出
     */
    @Test
    @DisplayName("契约层不引入厂商 SDK 时构建通过 —— 规则不得误杀合法依赖")
    void cleanContractLayerBuildsSuccessfully(@TempDir Path tempDir)
            throws IOException, InterruptedException {
        Path project = createCleanProject(tempDir);

        MavenRunner.Result result = MavenRunner.run(project, List.of("validate"));

        assertThat(result.exitCode())
                .as("干净的契约层必须能通过构建 —— 规则若误杀，只会被开发者关掉，约束名存实亡")
                .isZero();
        assertThat(result.output())
                .as("厂商禁令规则必须在契约层真正生效 —— 否则上一条用例的失败另有原因")
                .contains("enforce-vendor-sdk");
    }

    /**
     * 契约层的每个模块都必须声明自己受厂商禁令管辖。
     *
     * <p><b>为什么这条要单独守</b>：
     * 厂商禁令的开关是 {@code vendor.guard.skip} 属性，
     * 默认 {@code true}（不生效）——
     * 因为 {@code agent-platform-adapter} <b>应该</b>引用厂商 SDK。
     * 于是「新增一个契约层模块却忘了打开开关」成了一个静默的失败模式：
     * 模块建好了，构建也过，但约束对它形同虚设。
     * 这条用例把这个失败模式变成显式的。
     *
     * @throws IOException 读取文件失败时抛出
     */
    @Test
    @DisplayName("每个契约层模块都显式打开厂商禁令 —— 新增模块不得静默漏掉")
    void everyContractModuleOptsIntoTheVendorGuard() throws IOException {
        for (String module : CONTRACT_MODULES) {
            Path pom = platformRoot().resolve(module).resolve("pom.xml");

            assertThat(pom)
                    .as("契约层模块 %s 的 pom 必须存在", module)
                    .isRegularFile();

            String content = Files.readString(pom, StandardCharsets.UTF_8);

            assertThat(content)
                    .as("契约层模块 %s 必须显式把 vendor.guard.skip 置为 false —— "
                            + "默认值 true 意味着该模块不受厂商禁令管辖", module)
                    .contains("<vendor.guard.skip>false</vendor.guard.skip>");
        }
    }

    /**
     * 厂商禁令的规则本体必须只存在于契约层之外的公共位置，且带开关。
     *
     * <p><b>为什么这条有意义</b>：
     * 规则本体若被复制到各模块，坐标清单就会分叉 ——
     * 有人加了一个厂商坐标，忘了同步另一处，约束就出现缺口。
     * 本用例守着「规则只有一处」。
     *
     * @throws IOException 读取文件失败时抛出
     */
    @Test
    @DisplayName("厂商禁令规则本体集中管理且带开关 —— 坐标清单不得在多处分叉")
    void vendorGuardRuleIsCentralisedAndSwitchable() throws IOException {
        String parentPom = Files.readString(platformRoot().resolve("pom.xml"), StandardCharsets.UTF_8);

        assertThat(parentPom)
                .as("父 pom 必须集中声明厂商禁令的规则本体")
                .contains("<id>enforce-vendor-sdk</id>")
                .contains("<skip>${vendor.guard.skip}</skip>");

        for (String module : CONTRACT_MODULES) {
            Path pom = platformRoot().resolve(module).resolve("pom.xml");
            String content = Files.readString(pom, StandardCharsets.UTF_8);

            assertThat(content)
                    .as("契约层模块 %s 不得复制规则本体 —— 坐标清单会分叉，约束出现缺口", module)
                    .doesNotContain("<id>enforce-vendor-sdk</id>");
        }
    }

    /**
     * 构造一个引入厂商 SDK 的最小工程 —— 继承<b>工程当前的</b>父 pom。
     *
     * <p><b>为什么把父 pom 复制进探针目录，而不是用 {@code relativePath} 指向源码目录</b>：
     * 实测（{@code relativePath} 指向目录）：Maven 会<b>优先使用本地仓库里的 parent 构件</b>，
     * 只有当仓库里找不到时才回退到 {@code relativePath} 指向的文件。
     * 这意味着「复制父 pom 到探针目录」与「指向源码目录」两种写法行为不同 ——
     * 后者会读到<b>上一次安装进本地仓库的旧版父 pom</b>。
     * 于是测试结果会取决于本地仓库的状态：
     * 刚改完父 pom、还没跑过安装时，测试会读到旧规则而误判「规则没生效」。
     * 把父 pom <b>复制</b>进探针目录并让 {@code relativePath} 指向它，
     * 才能保证测的永远是工程当前这一刻的规则。
     *
     * <p><b>为什么继承父 pom 而不是自己写一份规则</b>：
     * 规则本体与开关都在父 pom 里 ——
     * 只有继承父 pom，构造出来的工程才会带上与真实契约层<b>完全一致</b>的规则配置。
     * 若自己写一份规则，测的就不是生产配置了。
     *
     * @param tempDir 临时目录
     * @return 工程目录
     * @throws IOException 写文件失败时抛出
     */
    private static Path createViolatingProject(Path tempDir) throws IOException {
        Path project = tempDir.resolve("violating-project");
        Files.createDirectories(project.resolve("src/main/java"));

        // system 作用域依赖不需要下载 —— 测试完全离线可跑。
        Files.writeString(project.resolve("src/main/java/VendorProbe.java"), """
                public final class VendorProbe {
                    private VendorProbe() {
                    }
                }
                """);
        Files.writeString(project.resolve("vendor-probe.jar"), "");
        copyParentPom(project);

        Files.writeString(project.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>io.github.itaudio.agentplatform</groupId>
                    <artifactId>agent-platform-parent</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                    <relativePath>parent-pom.xml</relativePath>
                  </parent>
                  <artifactId>vendor-guard-probe</artifactId>
                  <properties>
                    <vendor.guard.skip>false</vendor.guard.skip>
                  </properties>
                  <dependencies>
                    <dependency>
                      <groupId>%s</groupId>
                      <artifactId>%s</artifactId>
                      <version>%s</version>
                      <scope>system</scope>
                      <systemPath>${project.basedir}/vendor-probe.jar</systemPath>
                    </dependency>
                  </dependencies>
                </project>
                """.formatted(
                        VIOLATING_GROUP_ID, VIOLATING_ARTIFACT_ID, VIOLATING_VERSION));
        return project;
    }

    /**
     * 把工程当前的父 pom 复制进探针目录。
     *
     * <p><b>为什么必须复制而不是引用</b>：
     * 见 {@link #createViolatingProject} 的说明 ——
     * Maven 对 {@code relativePath} 指向的<b>目录</b>会优先用本地仓库里的 parent 构件，
     * 只有「复制成文件并直接指向该文件」才必然读到工程当前这一刻的规则。
     *
     * @param project 探针工程目录
     * @throws IOException 复制失败时抛出
     */
    private static void copyParentPom(Path project) throws IOException {
        Files.copy(
                platformRoot().resolve("pom.xml"),
                project.resolve("parent-pom.xml"),
                StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * 构造一个干净的最小工程 —— 继承父 pom，带契约层的开关设置。
     *
     * @param tempDir 临时目录
     * @return 工程目录
     * @throws IOException 写文件失败时抛出
     */
    private static Path createCleanProject(Path tempDir) throws IOException {
        Path project = tempDir.resolve("clean-project");
        Files.createDirectories(project.resolve("src/main/java"));

        Files.writeString(project.resolve("src/main/java/CleanProbe.java"), """
                public final class CleanProbe {
                    private CleanProbe() {
                    }
                }
                """);

        Files.writeString(project.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>io.github.itaudio.agentplatform</groupId>
                    <artifactId>agent-platform-parent</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                    <relativePath>parent-pom.xml</relativePath>
                  </parent>
                  <artifactId>vendor-guard-clean-probe</artifactId>
                  <properties>
                    <vendor.guard.skip>false</vendor.guard.skip>
                  </properties>
                  <dependencies>
                    <!--
                      契约层本就允许的依赖（spec 的 YAML 解析实现）——
                      放进来是为了让「清单写太宽导致误杀」这条路真的被走一遍。
                      没有依赖可杀时，误杀无从暴露。
                    -->
                    <dependency>
                      <groupId>org.yaml</groupId>
                      <artifactId>snakeyaml</artifactId>
                      <version>2.3</version>
                    </dependency>
                  </dependencies>
                </project>
                """);
        copyParentPom(project);
        return project;
    }

    /**
     * 定位平台工程根目录。
     *
     * <p><b>为什么不能靠当前工作目录</b>：
     * Surefire 的工作目录是<b>模块目录</b>（{@code agent-platform-e2e}），
     * 不是仓库根。测试要读父 pom 与契约层模块的 pom，
     * 必须自己定位到根。
     *
     * @return 平台工程根目录
     */
    private static Path platformRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isDirectory(current.resolve("agent-platform-spi"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException(
                "未能定位平台工程根目录（当前工作目录：" + Path.of("").toAbsolutePath() + "）");
    }
}
