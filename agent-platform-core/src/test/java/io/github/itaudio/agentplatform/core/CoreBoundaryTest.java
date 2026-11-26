package io.github.itaudio.agentplatform.core;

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
 * core 模块的边界守护测试。
 *
 * <p>core 依赖 adapter 以产出框架智能体句柄，但 core 的字节码里
 * <b>不得出现任何 {@code io/agentscope} 字符串</b> ——
 * 框架类型只允许存在于 adapter 内部。
 *
 * <p>禁用范围是<b>全部</b>框架制品（{@code io/agentscope}），
 * 而不只是 {@code io/agentscope/harness}：core 编译期经
 * {@code adapter → harness → core} 持有 {@code io.agentscope.core}
 * （{@code AgentState} / {@code Msg} / {@code Toolkit} 等），
 * 只禁 harness 会让 core 直接引用这些类型通过检查。
 *
 * <p><b>不依赖当前工作目录</b>：编译产物目录经<b>本测试类自身的 classpath 位置</b>
 * 反查（测试类位于 {@code target/test-classes}，其同级即 {@code target/classes}），
 * 而非用相对路径 {@code target/classes} —— 后者要求 Surefire 的工作目录
 * 恰好是模块目录，从仓库根目录运行时就会扫空并"空转通过"。
 *
 * <p>断言为<b>硬失败</b>（不使用 {@code Assumptions} 跳过）：
 * 目标目录不存在或扫不到任何 {@code .class} 时判失败，
 * 避免"空转通过"让整个边界保证形同虚设。
 */
class CoreBoundaryTest {

    /** 被禁的框架包前缀。 */
    private static final String FORBIDDEN_PACKAGE = "io/agentscope";

    @Test
    void coreClassesMustNotReferenceAgentScopeFramework() throws IOException {
        Path classesRoot = resolveMainClassesRoot();

        assertThat(classesRoot)
                .as("core 模块的编译产物目录必须存在（经 classpath 反查，不依赖当前工作目录）")
                .isDirectory();

        List<Path> classFiles;
        try (Stream<Path> paths = Files.walk(classesRoot)) {
            classFiles = paths
                    .filter(path -> path.toString().endsWith(".class"))
                    .toList();
        }

        assertThat(classFiles)
                .as("core 模块的编译产物不能为空")
                .isNotEmpty();

        List<String> offendingClasses = classFiles.stream()
                .filter(CoreBoundaryTest::containsForbiddenPackage)
                .map(path -> classesRoot.relativize(path).toString())
                .toList();

        assertThat(offendingClasses)
                .as("core 的编译产物不得引用 %s —— 框架类型只允许存在于 adapter 内部", FORBIDDEN_PACKAGE)
                .isEmpty();
    }

    /**
     * 反查 core 的主编译产物目录。
     *
     * <p>以本测试类的 classpath 位置为锚点：本类位于
     * {@code agent-platform-core/target/test-classes}，
     * 其同级目录 {@code classes} 即主编译产物目录。
     *
     * @return 主编译产物目录
     * @throws IllegalStateException 无法从 classpath 定位时抛出
     */
    private static Path resolveMainClassesRoot() {
        URL location = CoreBoundaryTest.class.getProtectionDomain().getCodeSource().getLocation();
        if (location == null) {
            throw new IllegalStateException("无法从 classpath 定位 core 的编译产物目录");
        }
        Path testClassesRoot;
        try {
            testClassesRoot = Path.of(location.toURI());
        } catch (Exception exception) {
            throw new IllegalStateException("无法解析 core 的编译产物目录: " + location, exception);
        }
        if (!Files.isDirectory(testClassesRoot)) {
            throw new IllegalStateException("core 的测试编译产物目录不存在: " + testClassesRoot);
        }
        Path classesRoot = testClassesRoot.resolveSibling("classes");
        if (!Files.isDirectory(classesRoot)) {
            throw new IllegalStateException("core 的主编译产物目录不存在: " + classesRoot);
        }
        return classesRoot;
    }

    /**
     * 判断 class 文件的常量池中是否含有被禁的框架包字符串。
     *
     * @param classFile 待检查的 class 文件
     * @return 是否含有被禁字符串
     */
    private static boolean containsForbiddenPackage(Path classFile) {
        try {
            return new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1)
                    .contains(FORBIDDEN_PACKAGE);
        } catch (IOException exception) {
            throw new AssertionError("无法检查编译产物: " + classFile, exception);
        }
    }
}
