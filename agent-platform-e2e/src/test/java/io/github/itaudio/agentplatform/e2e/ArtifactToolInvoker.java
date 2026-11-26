package io.github.itaudio.agentplatform.e2e;

import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
import io.github.itaudio.agentplatform.plugin.tool.Parameter;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 制品包工具调用器 —— 真执行**已发布制品**里的业务工具。
 *
 * <p><b>它做什么</b>：从制品仓库里取出已发布的制品包，
 * 用一个 {@link URLClassLoader} 加载其中的工具类字节码，
 * 找到标了 {@link AgentTool} 的方法并真的调用它。
 *
 * <p><b>为什么必须加载制品里的字节码，而不是直接调用测试里的类</b>：
 * §10.1 的验收句是「调用 → 产出一致结果」，
 * 而「一致」的前提是<b>调用的是被发布出去的那份工具</b>。
 * 若测试直接调用自己写的同名方法，
 * 就变成「测试自己造的数据自己读回来」——
 * 制品里工具类根本没被编译、没被打包、没被发布，测试依然绿。
 *
 * <p><b>类加载器为什么能工作</b>：
 * 工具类只依赖 {@code agent-platform-maven-plugin} 的 {@code @AgentTool} 注解
 * （该注解在测试进程的 classpath 上），
 * 业务逻辑本身不依赖任何外部类型 ——
 * 因此用「父加载器为当前测试类加载器」的 {@link URLClassLoader}
 * 即可加载并执行，无需自建依赖图。
 *
 * <p><b>失败时明确失败</b>：找不到工具类、找不到工具方法、调用抛异常 ——
 * 一律转成失败的 {@link InvocationResult}，绝不返回空串冒充成功。
 */
final class ArtifactToolInvoker implements AgentInvoker {

    /** 制品包内工具类产物目录。 */
    private static final String LIB_DIRECTORY = "lib";

    /** 工具类全名 —— 与生成工程里写的包名与类名一致。 */
    private static final String TOOL_CLASS_NAME = GeneratedProjectFixture.PACKAGE_ROOT
            + ".tools.AgentTools";

    /** 工具方法名。 */
    private static final String TOOL_METHOD_NAME = "queryOrder";

    /** 工具方法的入参名 —— 订单标识。 */
    private static final String TOOL_ARGUMENT_NAME = "orderId";

    /** 工具方法的入参名 —— 是否返回详情。 */
    private static final String TOOL_VERBOSE_ARGUMENT_NAME = "verbose";

    /** 制品包目录 —— 里面是 agent.yaml / lib / manifest.json。 */
    private final Path packageDirectory;

    /** 工具类加载器。 */
    private final ClassLoader toolClassLoader;

    /**
     * 构造调用器。
     *
     * @param packageDirectory 制品包目录
     * @throws IOException 制品包内工具目录不存在时抛出
     */
    private ArtifactToolInvoker(Path packageDirectory) throws IOException {
        this.packageDirectory = packageDirectory;
        Path libraryDirectory = packageDirectory.resolve(LIB_DIRECTORY);
        if (!Files.isDirectory(libraryDirectory)) {
            throw new IOException("制品包里没有工具类产物目录: " + libraryDirectory);
        }
        try {
            this.toolClassLoader = new URLClassLoader(
                    new URL[] {libraryDirectory.toUri().toURL()},
                    ArtifactToolInvoker.class.getClassLoader());
        } catch (MalformedURLException exception) {
            throw new IOException("制品工具类目录的 URL 非法: " + libraryDirectory, exception);
        }
    }

    /**
     * 从制品仓库里按坐标构造调用器。
     *
     * @param repositoryRoot 制品仓库根目录
     * @param groupId        组织标识
     * @param artifactId     构件标识
     * @param version        版本号
     * @return 调用器
     * @throws IOException 制品不存在时抛出
     */
    static ArtifactToolInvoker fromRepository(
            Path repositoryRoot, String groupId, String artifactId, String version)
            throws IOException {
        Path packageDirectory = repositoryRoot;
        for (String groupPart : groupId.split("\\.")) {
            packageDirectory = packageDirectory.resolve(groupPart);
        }
        packageDirectory = packageDirectory.resolve(artifactId).resolve(version);
        if (!Files.isDirectory(packageDirectory)) {
            throw new IOException("制品仓库里找不到已发布的制品包: " + packageDirectory);
        }
        return new ArtifactToolInvoker(packageDirectory);
    }

    @Override
    public InvocationResult invoke(AgentHandle agent, String sessionId, String input) {
        try {
            Class<?> toolClass = Class.forName(TOOL_CLASS_NAME, true, toolClassLoader);
            Method toolMethod = findToolMethod(toolClass);
            Object instance = toolClass.getDeclaredConstructor().newInstance();

            Object[] arguments = buildArguments(toolMethod, input);
            Object output = toolMethod.invoke(instance, arguments);
            return InvocationResult.success(output == null ? "" : String.valueOf(output));
        } catch (ClassNotFoundException exception) {
            return InvocationResult.failure(
                    "已发布的制品里找不到工具类: " + TOOL_CLASS_NAME + "（制品包 " + packageDirectory + "）");
        } catch (NoSuchMethodException exception) {
            return InvocationResult.failure(
                    "已发布的制品里找不到工具方法: " + TOOL_METHOD_NAME);
        } catch (InvocationTargetException exception) {
            return InvocationResult.failure(
                    "工具方法执行失败: " + exception.getTargetException().getMessage());
        } catch (ReflectiveOperationException exception) {
            return InvocationResult.failure("无法加载并执行已发布的工具类: " + exception.getMessage());
        }
    }

    /**
     * 找出标注了 {@link AgentTool} 的方法。
     *
     * @param toolClass 工具类
     * @return 工具方法
     * @throws NoSuchMethodException 找不到时抛出
     */
    private static Method findToolMethod(Class<?> toolClass) throws NoSuchMethodException {
        for (Method method : toolClass.getDeclaredMethods()) {
            if (method.isAnnotationPresent(AgentTool.class)) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(
                "工具类 " + toolClass.getName() + " 上没有标注 @AgentTool 的方法");
    }

    /**
     * 构造工具方法的入参 —— 按 {@link Parameter} 声明的名字与类型。
     *
     * <p><b>为什么按参数注解构造而不是按位置硬塞</b>：
     * 参数顺序是实现细节，参数名与类型才是调用契约。
     * 按契约构造入参，工具方法改参数顺序时这条链路依然成立。
     *
     * <p><b>布尔型入参怎么来</b>：
     * 调用端口只给一个<b>字符串</b>输入。布尔入参按其<b>默认值</b>填充
     * （{@code false}）—— 那正是「不返回详情字段」这一默认语义。
     *
     * @param toolMethod 工具方法
     * @param input      调用输入
     * @return 入参数组
     */
    private static Object[] buildArguments(Method toolMethod, String input) {
        List<Object> arguments = new ArrayList<>();
        java.lang.reflect.Parameter[] parameters = toolMethod.getParameters();
        for (int index = 0; index < parameters.length; index++) {
            Parameter parameter = parameters[index].getAnnotation(Parameter.class);
            String name = parameter == null ? parameters[index].getName() : parameter.name();
            if (TOOL_ARGUMENT_NAME.equals(name)) {
                arguments.add(input);
                continue;
            }
            if (TOOL_VERBOSE_ARGUMENT_NAME.equals(name)) {
                arguments.add(Boolean.FALSE);
                continue;
            }
            throw new IllegalStateException(
                    "工具方法存在未预期的参数: " + name + "（期望 " + TOOL_ARGUMENT_NAME
                            + " 或 " + TOOL_VERBOSE_ARGUMENT_NAME + "）");
        }
        return arguments.toArray();
    }
}
