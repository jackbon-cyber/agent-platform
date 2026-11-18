package com.company.bj.agent.platform.spi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * spi 模块的<b>零框架依赖</b>边界守护。
 *
 * <p><b>为什么 spi 必须零框架</b>：
 * spi 是全部端口的<b>契约面</b> ——
 * 「换一个实现不换调用方」这条可插拔承诺，
 * 完全建立在「契约的类型签名里不出现任何框架或厂商类型」之上。
 * 一旦 spi 的签名里出现某个框架的类型，
 * 换框架就得改契约，进而改所有实现与所有调用方 ——
 * 承诺当场失效，而且这种失效是<b>静默</b>的：
 * 编译通过，运行时才在换框架那天炸。
 *
 * <p><b>为什么不能用依赖封杀（bannedDependencies）来守护</b>：
 * 依赖封杀管的是「spi 能不能依赖某个制品」，
 * 而约束管的是「spi 的<b>类型签名</b>里有没有那个制品的类型」 ——
 * 两件事不等价。被禁的依赖完全可能经<b>传递</b>引入
 * （如同级 {@code spec} 模块带来的 jackson），
 * 此时依赖封杀会误伤，而契约其实干干净净。
 * 因此这一条必须在<b>字节码层面</b>检查：
 * 编译产物的常量池里是否引用了被禁的包 ——
 * 那才是「类型签名里出现了该类型」的准确对应物。
 *
 * <p><b>为什么扫描全部编译产物而不是只看新增的端口包</b>：
 * 边界一旦被突破，突破点可以是任何位置 ——
 * 新增的端口、修改过的既有契约、乃至某个工具类。
 * 只扫一部分等于把边界划在需要守的地方之外。
 *
 * <p><b>不依赖当前工作目录</b>：编译产物目录经<b>本测试类自身的 classpath 位置</b>
 * 反查（测试类位于 {@code target/test-classes}，其同级即 {@code target/classes}），
 * 而非用相对路径 {@code target/classes} —— 后者要求 Surefire 的工作目录
 * 恰好是模块目录，从仓库根目录运行时就会扫空并「空转通过」。
 *
 * <p>断言为<b>硬失败</b>（不使用 {@code Assumptions} 跳过）：
 * 目标目录不存在或扫不到任何 {@code .class} 时判失败，
 * 避免「空转通过」让整个边界保证形同虚设。
 */
class SpiBoundaryTest {

    /** 被禁的包前缀 —— 智能体框架。 */
    private static final String FORBIDDEN_AGENT_FRAMEWORK = "io/agentscope";

    /** 被禁的包前缀 —— Spring 体系。 */
    private static final String FORBIDDEN_SPRING = "org/springframework";

    /** 被禁的包前缀 —— 序列化框架。 */
    private static final String FORBIDDEN_JSON = "com/fasterxml/jackson";

    /** 被禁的包前缀 —— 持久化与中间件客户端。 */
    private static final String FORBIDDEN_CLIENTS = "org/apache/rocketmq";

    /** 全部被禁的包前缀。 */
    private static final List<String> FORBIDDEN_PACKAGES = List.of(
            FORBIDDEN_AGENT_FRAMEWORK,
            FORBIDDEN_SPRING,
            FORBIDDEN_JSON,
            FORBIDDEN_CLIENTS);

    @Test
    void spiClassesMustNotReferenceFrameworkOrVendorTypes() throws IOException {
        Path classesRoot = resolveMainClassesRoot();

        assertThat(classesRoot)
                .as("spi 模块的编译产物目录必须存在（经 classpath 反查，不依赖当前工作目录）")
                .isDirectory();

        List<Path> classFiles;
        try (Stream<Path> paths = Files.walk(classesRoot)) {
            classFiles = paths
                    .filter(path -> path.toString().endsWith(".class"))
                    .toList();
        }

        assertThat(classFiles)
                .as("spi 模块的编译产物不能为空")
                .isNotEmpty();

        List<String> offendingClasses = classFiles.stream()
                .filter(SpiBoundaryTest::referencesForbiddenPackage)
                .map(path -> classesRoot.relativize(path).toString())
                .toList();

        assertThat(offendingClasses)
                .as("spi 的编译产物不得引用 %s —— 契约里出现框架或厂商类型会让「换实现不改调用方」当场失效",
                        FORBIDDEN_PACKAGES)
                .isEmpty();
    }

    /**
     * 反查 spi 的主编译产物目录。
     *
     * <p>以本测试类的 classpath 位置为锚点：本类位于
     * {@code agent-platform-spi/target/test-classes}，
     * 其同级目录 {@code classes} 即主编译产物目录。
     *
     * @return 主编译产物目录
     * @throws IllegalStateException 无法从 classpath 定位时抛出
     */
    private static Path resolveMainClassesRoot() {
        URL location = SpiBoundaryTest.class.getProtectionDomain().getCodeSource().getLocation();
        if (location == null) {
            throw new IllegalStateException("无法从 classpath 定位 spi 的编译产物目录");
        }
        Path testClassesRoot;
        try {
            testClassesRoot = Path.of(location.toURI());
        } catch (Exception exception) {
            throw new IllegalStateException("无法解析 spi 的编译产物目录: " + location, exception);
        }
        if (!Files.isDirectory(testClassesRoot)) {
            throw new IllegalStateException("spi 的测试编译产物目录不存在: " + testClassesRoot);
        }
        Path classesRoot = testClassesRoot.resolveSibling("classes");
        if (!Files.isDirectory(classesRoot)) {
            throw new IllegalStateException("spi 的主编译产物目录不存在: " + classesRoot);
        }
        return classesRoot;
    }

    /**
     * 判断 class 文件的常量池中是否含有被禁的包字符串。
     *
     * @param classFile 待检查的 class 文件
     * @return 是否含有被禁字符串
     */
    private static boolean referencesForbiddenPackage(Path classFile) {
        String content;
        try {
            content = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
        } catch (IOException exception) {
            throw new AssertionError("无法检查编译产物: " + classFile, exception);
        }
        return FORBIDDEN_PACKAGES.stream().anyMatch(content::contains);
    }
}
