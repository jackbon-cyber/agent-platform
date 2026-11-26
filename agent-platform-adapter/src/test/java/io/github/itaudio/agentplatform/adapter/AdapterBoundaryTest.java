package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 适配隔离层的边界守护测试。
 *
 * <p>本测试守护「AgentScope 框架类型不得出现在 adapter 的对外公开 API 上」这一契约：
 * 反射扫描 adapter 对外公开类型的字段 / 方法签名 / 返回类型，
 * 断言其中不含任何 {@code io.agentscope} 类型。
 *
 * <p>断言为<b>硬失败</b>（不使用 {@code Assumptions}）：一旦隔离层被绕过，
 * 测试必须失败，而不是因「扫不到东西」空转通过。
 *
 * <p><b>core 侧的边界断言不在本测试内</b>：core 编译在 adapter 之后，
 * 其 {@code target/classes} 在 adapter 测试运行时并不存在。
 * core 自身的边界守护由 core 模块内的测试承担（详见 plan 的 Task 3）。
 */
class AdapterBoundaryTest {

    /** 框架包名前缀（反射用，点号形式）。 */
    private static final String FORBIDDEN_PACKAGE = "io.agentscope";

    /**
     * adapter 模块的编译产物目录（相对模块根）。
     *
     * <p><b>为什么不能写死 {@code target/classes}</b>：构建目录可能被挪到
     * {@code target} 之外（Windows 下 {@code target/surefire-reports} 会被
     * IDE 索引器长期占用，导致 {@code maven-clean-plugin} 删不掉整个
     * {@code target}）。因此这里按 Maven 实际输出目录探测，而非假定路径。
     */
    private static final Path ADAPTER_CLASSES_ROOT = resolveCompiledClassesRoot();

    /**
     * 探测 adapter 模块的编译产物目录。
     *
     * <p>优先取 Maven 注入的 {@code project.build.outputDirectory}；
     * 拿不到时退回到常见的两种布局。
     *
     * @return 编译产物目录
     */
    private static Path resolveCompiledClassesRoot() {
        String configured = System.getProperty("project.build.outputDirectory");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        Path inTarget = Path.of("target", "classes");
        if (Files.isDirectory(inTarget)) {
            return inTarget;
        }
        return Path.of("build", "classes");
    }

    /**
     * adapter 对外公开的类型清单 —— 平台的公共门面。
     *
     * <p>这些都是 core / runtime / server 层直接依赖的类型，它们的签名直接决定了
     * 框架类型能否越过边界。
     */
    private static final List<Class<?>> PUBLIC_API_TYPES = List.of(
            HarnessAgentFacade.class,
            HarnessAgentBuilder.class,
            AgentStateAccessor.class,
            CapabilityDegradation.class,
            AgentScopeVersions.class,
            // 权限与追踪门面：其公开签名同样不得出现框架类型
            PermissionFacade.class,
            PermissionRules.class,
            TracingFacade.class,
            // Task 5 第 2 批：知识检索与沙箱后端的 adapter 实现 ——
            // 它们的公开签名同样不得出现框架类型，也不得出现第三方 SDK 类型。
            io.github.itaudio.agentplatform.adapter.knowledge.http.HttpKnowledgeProvider.class,
            io.github.itaudio.agentplatform.adapter.knowledge.http.RetrievalServiceClient.class,
            io.github.itaudio.agentplatform.adapter.knowledge.http.KnowledgeServiceClient.class,
            io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalKnowledgeProvider.class,
            io.github.itaudio.agentplatform.adapter.sandbox.container.ContainerSandboxBackend.class,
            io.github.itaudio.agentplatform.adapter.sandbox.kubernetes.KubernetesSandboxBackend.class,
            io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner.class,
            // Task 5 第 3 批：技能来源的 adapter 实现 ——
            // 它们的公开签名同样不得出现框架类型，也不得出现第三方 SDK 类型
            // （Git 客户端 SDK / 数据库驱动）。
            io.github.itaudio.agentplatform.adapter.skill.git.GitSkillRepository.class,
            io.github.itaudio.agentplatform.adapter.skill.jdbc.JdbcSkillRepository.class,
            io.github.itaudio.agentplatform.adapter.skill.file.FileSkillRepository.class,
            // Task 6：MCP 传输实现 ——
            // 它们的公开签名同样不得出现框架类型，也不得出现第三方 SDK 类型
            // （MCP Java SDK / HTTP 客户端 SDK）。
            io.github.itaudio.agentplatform.adapter.mcp.HttpMcpClient.class,
            io.github.itaudio.agentplatform.adapter.mcp.StdioMcpClient.class,
            io.github.itaudio.agentplatform.adapter.mcp.DefaultMcpClientFactory.class,
            io.github.itaudio.agentplatform.adapter.mcp.McpJsonCodec.class,
            io.github.itaudio.agentplatform.adapter.mcp.JacksonMcpJsonCodec.class,
            // Task 3：消息总线与模型层的 adapter 实现 ——
            // 它们的公开签名同样不得出现框架类型，也不得出现第三方 SDK 类型
            // （消息中间件客户端 SDK / 模型厂商 SDK）。
            io.github.itaudio.agentplatform.adapter.message.memory.InMemoryMessageBus.class,
            io.github.itaudio.agentplatform.adapter.message.file.FileMessageBus.class,
            io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider.class,
            io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider.class,
            io.github.itaudio.agentplatform.adapter.model.gateway.AiGatewayAdapter.class,
            // 框架调用实现 ——
            // 它驱动框架智能体，但公开签名只含平台类型
            // （AgentHandle / 字符串 / InvocationResult），框架类型不出签名。
            FrameworkAgentInvoker.class);

    /**
     * <b>框架桥接类型</b> —— 实现框架接口、因而<b>必然</b>在签名上出现框架类型的类型。
     *
     * <p><b>为什么单列一份清单，而不是把它们排除在守护之外</b>：
     * 框架要求「实现框架接口」时，实现接口的方法签名由框架定死
     * （如 {@code AgentTool.callAsync} 返回框架的 {@code Mono<ToolResultBlock>}），
     * 降不了可见性。这类类型<b>就是</b>框架接入点 ——
     * 它们的存在是设计的一部分，不是漏洞。
     *
     * <p><b>但它们仍受一条硬约束</b>：除框架类型外，
     * <b>不得出现任何第三方技术栈类型</b>，也<b>不得有返回 {@code Object} 的公开方法</b> ——
     * 见 {@link #frameworkBridgeTypesMustNotExposeThirdPartyStackTypes()}。
     * 「是框架桥接」只豁免框架类型，不豁免其它一切。
     */
    private static final List<Class<?>> FRAMEWORK_BRIDGE_TYPES = List.of(
            // Task 6：MCP 工具的框架桥接 ——
            // 实现框架的 AgentTool 接口是接入框架的必要条件，
            // 但它除框架类型外不得暴露任何第三方 SDK 类型。
            io.github.itaudio.agentplatform.adapter.mcp.McpFrameworkTool.class,
            // 多智能体：子智能体留痕中间件 ——
            // 实现框架的 MiddlewareBase 接口，签名必然含框架类型；
            // 但它除框架类型外不得暴露任何第三方 SDK 类型，也不得开擦除门。
            io.github.itaudio.agentplatform.adapter.SubAgentTraceMiddleware.class);

    @Test
    void adapterPublicTypesMustNotExposeAgentScopeTypes() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : PUBLIC_API_TYPES) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isPublic(field.getModifiers())) {
                    checkType(field.getGenericType(), type, "字段 " + field.getName(), violations);
                }
            }
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                checkType(method.getGenericReturnType(), type, "方法 " + method.getName() + " 的返回类型", violations);
                for (int index = 0; index < method.getParameterCount(); index++) {
                    checkType(
                            method.getGenericParameterTypes()[index],
                            type,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (!Modifier.isPublic(constructor.getModifiers())) {
                    continue;
                }
                for (int index = 0; index < constructor.getParameterCount(); index++) {
                    checkType(
                            constructor.getGenericParameterTypes()[index],
                            type,
                            "构造器第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
        }

        assertThat(violations)
                .as("adapter 的对外公开类型不得在任何签名上出现 %s 类型", FORBIDDEN_PACKAGE)
                .isEmpty();
    }

    @Test
    void adapterPublicTypesMustNotExposeAgentScopeTypesInSuperClassHierarchy() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : PUBLIC_API_TYPES) {
            Class<?> current = type.getSuperclass();
            while (current != null && current != Object.class) {
                checkType(current, type, "父类", violations);
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isPublic(field.getModifiers())) {
                        checkType(field.getGenericType(), type, "继承自 " + current.getSimpleName() + " 的字段", violations);
                    }
                }
                current = current.getSuperclass();
            }
            for (Class<?> implemented : type.getInterfaces()) {
                checkType(implemented, type, "实现的接口", violations);
            }
        }

        assertThat(violations)
                .as("adapter 的对外公开类型不得继承或实现 %s 类型", FORBIDDEN_PACKAGE)
                .isEmpty();
    }

    @Test
    void adapterMustNotExposeAnyFrameworkTypeAsAPublicMember() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : PUBLIC_API_TYPES) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType().getName().startsWith(FORBIDDEN_PACKAGE)) {
                    violations.add(type.getSimpleName() + "." + method.getName() + " 的返回类型");
                }
                for (Class<?> parameterType : method.getParameterTypes()) {
                    if (parameterType.getName().startsWith(FORBIDDEN_PACKAGE)) {
                        violations.add(type.getSimpleName() + "." + method.getName() + " 的参数类型");
                    }
                }
            }
        }

        assertThat(violations)
                .as("adapter 不得以 public 成员暴露任何 %s 类型", FORBIDDEN_PACKAGE)
                .isEmpty();
    }

    @Test
    void spiBuilderInterfaceMustNotExposeAnyErasureAccessor() {
        List<String> violations = new ArrayList<>();

        for (Method method : io.github.itaudio.agentplatform.spi.capability.AgentBuilder.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            if (method.getReturnType() == Object.class) {
                violations.add("spi.AgentBuilder." + method.getName() + "()");
            }
            if (method.getReturnType().getName().startsWith(FORBIDDEN_PACKAGE)) {
                violations.add("spi.AgentBuilder." + method.getName() + "()");
            }
        }

        assertThat(violations)
                .as("spi 的 AgentBuilder 不得提供任何返回 Object 的擦除访问器 —— 那等于在 SPI 上开一道绕过隔离层的门")
                .isEmpty();
    }

    @Test
    void adapterPublicTypesMustNotExposeAnyObjectReturningMethod() {
        // 防再犯守护：返回 Object 的公开方法即便不点名框架类型，
        // 也足以让调用方拿到「说不清是什么」的对象并自行强转 ——
        // 那与直接暴露框架类型是同一类边界漏洞。
        List<String> violations = new ArrayList<>();

        for (Class<?> type : PUBLIC_API_TYPES) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(type.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("adapter 的对外公开类型不得有返回 Object 的公开方法 —— 那是对适配边界的擦除访问器")
                .isEmpty();
    }

    /**
     * adapter 的公开 API 不得出现任何第三方技术栈类型。
     *
     * <p><b>为什么在 adapter 层也要守</b>：adapter 是「框架类型唯一合法出口」，
     * 但它<b>不是</b>第三方 SDK 的集散地 ——
     * RAG 与沙箱后端刻意用 JDK 内置能力实现（{@code java.net.http.HttpClient}、
     * {@link ProcessBuilder}），不引入 Docker SDK / K8s client / 检索服务 SDK。
     * 若将来有人图省事引入庞大 SDK，这条守护会当场失败。
     */
    @Test
    void adapterPublicTypesMustNotExposeThirdPartyStackTypes() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : PUBLIC_API_TYPES) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                checkStackType(method.getGenericReturnType(), type, "方法 " + method.getName() + " 的返回类型", violations);
                for (int index = 0; index < method.getGenericParameterTypes().length; index++) {
                    checkStackType(
                            method.getGenericParameterTypes()[index],
                            type,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (!Modifier.isPublic(constructor.getModifiers())) {
                    continue;
                }
                for (int index = 0; index < constructor.getGenericParameterTypes().length; index++) {
                    checkStackType(
                            constructor.getGenericParameterTypes()[index],
                            type,
                            "构造器第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
        }

        assertThat(violations)
                .as("adapter 的公开 API 不得出现第三方技术栈类型 —— RAG 与沙箱后端必须零新增第三方依赖")
                .isEmpty();
    }

    /**
     * 框架桥接类型除框架类型外，不得出现任何第三方技术栈类型。
     *
     * <p><b>为什么这条约束单列</b>：框架桥接类型<b>必然</b>在签名上出现框架类型
     * （那是它存在的理由），但「是桥接」不等于「可以顺手带出第三方 SDK」。
     * MCP Java SDK、HTTP 客户端 SDK 一旦从桥接类漏到公开签名上，
     * core / runtime 层就会间接依赖上它 —— 边界就漏了。
     */
    @Test
    void frameworkBridgeTypesMustNotExposeThirdPartyStackTypes() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : FRAMEWORK_BRIDGE_TYPES) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                checkStackType(method.getGenericReturnType(), type, "方法 " + method.getName() + " 的返回类型", violations);
                for (int index = 0; index < method.getGenericParameterTypes().length; index++) {
                    checkStackType(
                            method.getGenericParameterTypes()[index],
                            type,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (!Modifier.isPublic(constructor.getModifiers())) {
                    continue;
                }
                for (int index = 0; index < constructor.getGenericParameterTypes().length; index++) {
                    checkStackType(
                            constructor.getGenericParameterTypes()[index],
                            type,
                            "构造器第 " + (index + 1) + " 个参数",
                            violations);
                }
            }
        }

        assertThat(violations)
                .as("框架桥接类型除框架类型外不得出现第三方技术栈类型")
                .isEmpty();
    }

    /**
     * 框架桥接类型不得有返回 {@code Object} 的公开方法。
     *
     * <p>返回 {@code Object} 的擦除访问器足以让调用方拿到「说不清是什么」的对象
     * 并自行强转 —— 那与直接暴露框架类型是同一类边界漏洞，
     * 且在框架桥接这一层更危险（桥接类本就是框架类型的出口）。
     */
    @Test
    void frameworkBridgeTypesMustNotExposeAnyObjectReturningMethod() {
        List<String> violations = new ArrayList<>();

        for (Class<?> type : FRAMEWORK_BRIDGE_TYPES) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(type.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("框架桥接类型不得有返回 Object 的公开方法")
                .isEmpty();
    }

    /**
     * 判断类型是否属于被禁的第三方技术栈。
     *
     * @param type      待检查的类型
     * @param owner     拥有该签名的类型
     * @param position  签名位置描述
     * @param violations 违规收集器
     */
    private static void checkStackType(
            Type type, Class<?> owner, String position, List<String> violations) {
        if (type instanceof Class<?> raw) {
            String name = raw.getName();
            boolean forbidden = name.startsWith("io.kubernetes.")
                    || name.startsWith("com.github.dockerjava.")
                    || name.startsWith("co.elastic.")
                    || name.startsWith("org.elasticsearch.")
                    || name.startsWith("dev.langchain4j.")
                    || name.startsWith("org.springframework.ai.")
                    || name.startsWith("software.amazon.awssdk.");
            if (forbidden) {
                violations.add(owner.getSimpleName() + " 的" + position + " 引用了 " + name);
            }
            if (raw.isArray()) {
                checkStackType(raw.getComponentType(), owner, position, violations);
            }
            return;
        }
        if (type instanceof ParameterizedType parameterized) {
            checkStackType(parameterized.getRawType(), owner, position, violations);
            for (Type argument : parameterized.getActualTypeArguments()) {
                checkStackType(argument, owner, position, violations);
            }
        }
    }

    @Test
    void adapterCompiledClassesAreNotEmpty() throws IOException {
        assertThat(ADAPTER_CLASSES_ROOT)
                .as("adapter 模块的编译产物目录必须存在")
                .isDirectory();

        try (Stream<Path> paths = Files.walk(ADAPTER_CLASSES_ROOT)) {
            assertThat(paths.filter(path -> path.toString().endsWith(".class")).toList())
                    .as("adapter 模块的编译产物不能为空")
                    .isNotEmpty();
        }
    }

    /**
     * 判断类型（含泛型实参、数组元素类型）是否引用了被禁的框架包。
     *
     * @param type 待检查的类型
     * @param owner 拥有该签名的类型
     * @param position 签名位置描述，用于失败信息定位
     * @param violations 违规收集器
     */
    private static void checkType(Type type, Class<?> owner, String position, List<String> violations) {
        if (type instanceof Class<?> raw) {
            if (raw.getName().startsWith(FORBIDDEN_PACKAGE)) {
                violations.add(owner.getSimpleName() + " 的" + position + " 引用了 " + raw.getName());
            }
            if (raw.isArray()) {
                checkType(raw.getComponentType(), owner, position, violations);
            }
            return;
        }
        if (type instanceof ParameterizedType parameterized) {
            checkType(parameterized.getRawType(), owner, position, violations);
            for (Type argument : parameterized.getActualTypeArguments()) {
                checkType(argument, owner, position, violations);
            }
        }
    }
}
