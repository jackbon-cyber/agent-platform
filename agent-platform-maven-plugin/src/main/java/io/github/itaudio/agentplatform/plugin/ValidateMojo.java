package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
import io.github.itaudio.agentplatform.plugin.tool.AgentToolSignatureValidator;
import io.github.itaudio.agentplatform.plugin.tool.ToolViolation;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

/**
 * {@code agent:validate} —— 智能体定义的前置校验。
 *
 * <p><b>校验三类内容</b>（tasks.md 8.5）：
 * <ol>
 *   <li><b>定义结构合法性</b> —— 复用 {@code AgentSpecParser.parseStrict}，
 *       未知字段报错并定位到行列；</li>
 *   <li><b>能力标识可识别性</b> —— 判定依据是契约全表（14 项）；</li>
 *   <li><b>工具方法签名与参数定义</b> —— 逐方法检查 {@code @AgentTool} 与 {@code @Parameter}。</li>
 * </ol>
 *
 * <p><b>任一类失败即终止</b>并给出<b>可定位错误</b>：
 * 抛 {@link MojoFailureException}，消息里逐条列出
 * 「字段路径 + 行列」或「工具类#方法 + 原因」。
 *
 * <p><b>为什么校验内核不在本类里</b>：
 * 校验逻辑抽到了 {@link AgentDefinitionValidator}（不依赖 Maven 运行时），
 * 于是三类非法输入都能用纯单元测试覆盖；本类只做「读文件 → 调内核 → 翻译成构建失败」。
 */
@Mojo(
        name = "validate",
        defaultPhase = LifecyclePhase.VALIDATE,
        requiresProject = true,
        threadSafe = true,
        requiresDependencyResolution = ResolutionScope.COMPILE)
public final class ValidateMojo extends AbstractMojo {

    /** 智能体定义文件（相对工程根目录）。 */
    @Parameter(property = "agent.specFile", defaultValue = "src/main/resources/agent.yaml")
    private String specFile;

    /** 业务工具类所在的包名（相对工程根目录的点分路径）。 */
    @Parameter(property = "agent.toolPackages")
    private List<String> toolPackages = new ArrayList<>();

    /** 工程根目录。 */
    @Parameter(defaultValue = "${project.basedir}", readonly = true)
    private File basedir;

    /** 当前工程。 */
    @Parameter(defaultValue = "${project}", readonly = true)
    private MavenProject project;

    /**
     * 执行校验。
     *
     * @throws MojoFailureException 校验不通过时抛出（终止构建）
     * @throws MojoExecutionException 读取文件或扫描工具类失败时抛出
     */
    @Override
    public void execute() throws MojoFailureException, MojoExecutionException {
        Path specPath = basedir.toPath().resolve(specFile).normalize();
        if (!Files.isRegularFile(specPath)) {
            throw new MojoFailureException(
                    "智能体定义文件不存在: " + specPath
                            + "（可用 -Dagent.specFile 指定其它路径）");
        }

        String yaml;
        try {
            yaml = Files.readString(specPath, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoExecutionException("读取智能体定义文件失败: " + specPath, exception);
        }

        List<Class<?>> toolClasses = discoverToolClasses();

        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(yaml, toolClasses);

        if (result.valid()) {
            getLog().info("智能体定义校验通过: " + specPath
                    + "（能力 " + result.spec().capabilities().size() + " 项，"
                    + "工具类 " + toolClasses.size() + " 个）");
            return;
        }

        List<String> descriptions = result.describe();
        StringBuilder message = new StringBuilder();
        message.append("智能体定义校验失败，共 ").append(descriptions.size()).append(" 项问题：");
        for (String description : descriptions) {
            message.append(System.lineSeparator()).append("  - ").append(description);
        }
        throw new MojoFailureException(message.toString());
    }

    /**
     * 扫描并加载业务工具类。
     *
     * <p><b>为什么用「扫描包路径 + 类加载器加载」而不是反射扫描 jar</b>：
     * mojo 运行在 Maven 进程的类加载器里，工程的编译产物在
     * {@code target/classes} —— 从编译输出目录读取是最直接、也最可预测的做法。
     *
     * @return 工具类列表
     * @throws MojoExecutionException 扫描或加载失败时抛出
     */
    private List<Class<?>> discoverToolClasses() throws MojoExecutionException {
        List<Class<?>> toolClasses = new ArrayList<>();
        Path classesDirectory = basedir.toPath().resolve("target").resolve("classes");
        if (!Files.isDirectory(classesDirectory)) {
            // 工程尚未编译 —— 没有可校验的工具类，不算失败（validate 阶段本就在编译之前）。
            return toolClasses;
        }

        for (String packageName : toolPackages) {
            Path packageDirectory = classesDirectory.resolve(packageName.replace('.', '/'));
            if (!Files.isDirectory(packageDirectory)) {
                continue;
            }
            try (var stream = Files.list(packageDirectory)) {
                List<Path> classFiles = stream
                        .filter(path -> path.getFileName().toString().endsWith(".class"))
                        .sorted()
                        .toList();
                for (Path classFile : classFiles) {
                    String relative = classesDirectory.relativize(classFile).toString();
                    String className = relative
                            .substring(0, relative.length() - ".class".length())
                            .replace('/', '.')
                            .replace('\\', '.');
                    try {
                        Class<?> loaded = loadClass(className);
                        if (loaded.isAnnotationPresent(AgentTool.class)
                                || hasToolMethods(loaded)) {
                            toolClasses.add(loaded);
                        }
                    } catch (ClassNotFoundException | LinkageError exception) {
                        throw new MojoExecutionException(
                                "加载工具类失败: " + className + "（" + exception + "）", exception);
                    }
                }
            } catch (IOException exception) {
                throw new MojoExecutionException("扫描工具类目录失败: " + packageDirectory, exception);
            }
        }
        return toolClasses;
    }

    /**
     * 加载类 —— 优先用工程编译输出目录的类加载器。
     *
     * @param className 类全名
     * @return 类
     * @throws ClassNotFoundException 找不到类时抛出
     */
    private Class<?> loadClass(String className) throws ClassNotFoundException {
        Path classesDirectory = basedir.toPath().resolve("target").resolve("classes");
        if (Files.isDirectory(classesDirectory)) {
            try (var loader = new java.net.URLClassLoader(
                    new java.net.URL[] {classesDirectory.toUri().toURL()},
                    getClass().getClassLoader())) {
                return loader.loadClass(className);
            } catch (java.io.IOException exception) {
                // 类加载器关闭失败不影响已加载的类 —— 继续走线程上下文类加载器。
                getLog().debug("类加载器关闭异常: " + exception.getMessage());
            }
        }
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null) {
            return contextLoader.loadClass(className);
        }
        return Class.forName(className);
    }

    /**
     * 判断类中是否有标注了 {@link AgentTool} 的方法。
     *
     * @param type 类
     * @return 是否有工具方法
     */
    private static boolean hasToolMethods(Class<?> type) {
        for (var method : type.getDeclaredMethods()) {
            if (method.isAnnotationPresent(AgentTool.class)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 列出工具类的违规项 —— 供测试与诊断使用。
     *
     * @param toolClass 工具类
     * @return 违规项
     */
    static List<ToolViolation> signatureViolations(Class<?> toolClass) {
        return AgentToolSignatureValidator.validate(toolClass);
    }

    /**
     * 工程根目录。
     *
     * @return 根目录
     */
    File basedir() {
        return basedir;
    }

    /**
     * 当前工程。
     *
     * @return 工程
     */
    MavenProject project() {
        return project;
    }
}
