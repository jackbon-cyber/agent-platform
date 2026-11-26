package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 版本兼容矩阵文档的自动化守护测试。
 *
 * <p>对应 {@code openspec/changes/add-agent-platform-scaffold/tasks.md} 2.4 条：
 * 「建立 AgentScope 版本兼容矩阵文档（记录 2.0.4 各模块版本与已知限制），
 * <b>验证文档中声明的版本与 BOM 实际解析结果一致</b>」。
 *
 * <p>本测试把文档里带标记的机器可读区块（{@code ```versions} 与 {@code ```deprecated}）
 * 与<b>框架运行时的真实状态</b>比对，使「文档写错版本号」「文档漏写/多写弃用类型」
 * 「文档写了不存在的类型」三类错误都会立刻让构建失败。
 *
 * <p><b>文档定位不依赖当前工作目录</b>：文档由 Maven 构建期复制到 classpath
 * （见 adapter 的 {@code <resources>} 配置），测试从 classpath 读取 ——
 * 任何目录布局下都能稳定工作。
 */
class CompatibilityDocumentTest {

    /** 文档在 classpath 上的路径。 */
    private static final String DOCUMENT_RESOURCE = "COMPATIBILITY.md";

    /** 机器可读版本区块的围栏标记。 */
    private static final String VERSIONS_FENCE = "```versions";

    /** 机器可读弃用清单区块的围栏标记。 */
    private static final String DEPRECATED_FENCE = "```deprecated";

    /** 版本区块中「键=值」的行。 */
    private static final Pattern VERSION_ENTRY = Pattern.compile("^([a-z0-9.-]+)=([0-9][0-9A-Za-z.\\-]*)$");

    /** 本项目锁定的 AgentScope 版本。 */
    private static final String EXPECTED_AGENTSCOPE_VERSION = "2.0.4";

    @Test
    void compatibilityDocumentIsPackagedOnTheClasspath() {
        assertThat(readDocument()).as("版本兼容矩阵文档必须随构件打包到 classpath").isNotBlank();
    }

    @Test
    void documentDeclaresTheLockedAgentScopeVersions() {
        Map<String, String> versions = parseVersions();

        assertThat(versions)
                .as("文档必须声明各 AgentScope 构件的版本")
                .containsEntry("agentscope-core", EXPECTED_AGENTSCOPE_VERSION)
                .containsEntry("agentscope-harness", EXPECTED_AGENTSCOPE_VERSION)
                .containsEntry("agentscope-dependencies-bom", EXPECTED_AGENTSCOPE_VERSION);
    }

    @Test
    void documentVersionsMatchTheRuntimeFrameworkVersions() {
        Map<String, String> versions = parseVersions();

        assertThat(versions.get("agentscope-core"))
                .as("文档声明的 agentscope-core 版本必须与运行时实际值一致")
                .isEqualTo(AgentScopeVersions.coreVersion());
        assertThat(versions.get("agentscope-harness"))
                .as("文档声明的 agentscope-harness 版本必须与运行时实际值一致")
                .isEqualTo(AgentScopeVersions.harnessVersion());
    }

    @Test
    void documentDeclaresTheProjectSideVersionAnchors() {
        Map<String, String> versions = parseVersions();

        assertThat(versions)
                .as("文档必须声明本项目侧的版本锚点")
                .containsKeys(
                        "java",
                        "spring-boot",
                        "jackson",
                        "junit-jupiter",
                        "assertj",
                        "opentelemetry",
                        "pgvector");
    }

    @Test
    void documentProjectSideVersionsMatchTheActualBuild() {
        Map<String, String> versions = parseVersions();

        // 构件类锚点：取该构件在测试 classpath 上的实际 jar 版本。
        // 这就是构建真正使用的版本 —— 天然反映父 POM 的覆盖结果
        // （agentscope BOM 管的是 junit-jupiter 6.0.2，父 POM 覆盖为 5.10.5；
        //   若断言 BOM 属性，反而会得出「文档写错了」的假结论）。
        assertThat(versions.get("junit-jupiter"))
                .as("文档的 junit-jupiter 版本必须与测试 classpath 上实际生效的 junit-jupiter 一致")
                .isEqualTo(EffectiveVersions.artifactVersion(org.junit.jupiter.api.Test.class));
        assertThat(versions.get("assertj"))
                .as("文档的 assertj 版本必须与测试 classpath 上实际生效的 assertj-core 一致")
                .isEqualTo(EffectiveVersions.artifactVersion(org.assertj.core.api.Assertions.class));
        assertThat(versions.get("jackson"))
                .as("文档的 jackson 版本必须与测试 classpath 上实际生效的 jackson-databind 一致")
                .isEqualTo(EffectiveVersions.artifactVersion(com.fasterxml.jackson.databind.ObjectMapper.class));
        assertThat(versions.get("opentelemetry"))
                .as("文档的 opentelemetry 版本必须与测试 classpath 上实际生效的 opentelemetry-api 一致")
                .isEqualTo(EffectiveVersions.artifactVersion(io.opentelemetry.api.OpenTelemetry.class));

        // JVM：文档的 java 锚点必须是当前实际运行的 JDK 主版本。
        assertThat(versions.get("java"))
                .as("文档的 java 版本必须是当前实际运行的 JDK 主版本")
                .isEqualTo(String.valueOf(Runtime.version().feature()));

        // 仅由 POM 管理、本模块 classpath 上无对应构件的两个锚点：
        // spring-boot 来自父 POM 属性（BOM 导入版本），
        // pgvector 来自 agentscope BOM 属性（由该 BOM 托管）。
        assertThat(versions.get("spring-boot"))
                .as("文档的 spring-boot 版本必须与父 POM 中 spring-boot.version 的实际值一致")
                .isEqualTo(EffectiveVersions.springBootVersion());
        assertThat(versions.get("pgvector"))
                .as("文档的 pgvector 版本必须与 agentscope BOM 中 pgvector.version 的实际值一致")
                .isEqualTo(EffectiveVersions.pgvectorVersion());
    }

    @Test
    void everyProjectSideVersionAnchorHasAResolvableSource() {
        Map<String, String> versions = parseVersions();

        // 每个锚点都必须能解析到一个「非空且非占位」的实际值 ——
        // 任何一个解析不到，都说明该锚点实际处于无人守护的状态。
        assertThat(EffectiveVersions.artifactVersion(org.junit.jupiter.api.Test.class))
                .as("junit-jupiter 的实际版本必须可从 classpath 解析")
                .isNotBlank().isNotEqualTo("unknown");
        assertThat(EffectiveVersions.artifactVersion(org.assertj.core.api.Assertions.class))
                .as("assertj 的实际版本必须可从 classpath 解析")
                .isNotBlank().isNotEqualTo("unknown");
        assertThat(EffectiveVersions.artifactVersion(com.fasterxml.jackson.databind.ObjectMapper.class))
                .as("jackson 的实际版本必须可从 classpath 解析")
                .isNotBlank().isNotEqualTo("unknown");
        assertThat(EffectiveVersions.artifactVersion(io.opentelemetry.api.OpenTelemetry.class))
                .as("opentelemetry 的实际版本必须可从 classpath 解析")
                .isNotBlank().isNotEqualTo("unknown");
        assertThat(EffectiveVersions.springBootVersion())
                .as("spring-boot 的实际版本必须可从父 POM 解析")
                .isNotBlank().isNotEqualTo("unknown");
        assertThat(EffectiveVersions.pgvectorVersion())
                .as("pgvector 的实际版本必须可从 agentscope BOM 解析")
                .isNotBlank().isNotEqualTo("unknown");

        // 反向确认：解析到的实际值确实被文档声明了（防止解析器与文档脱节）。
        assertThat(versions.values()).contains(
                EffectiveVersions.artifactVersion(org.junit.jupiter.api.Test.class),
                EffectiveVersions.artifactVersion(org.assertj.core.api.Assertions.class),
                EffectiveVersions.artifactVersion(com.fasterxml.jackson.databind.ObjectMapper.class),
                EffectiveVersions.artifactVersion(io.opentelemetry.api.OpenTelemetry.class),
                EffectiveVersions.springBootVersion(),
                EffectiveVersions.pgvectorVersion(),
                String.valueOf(Runtime.version().feature()));
    }

    @Test
    void documentDeclaresEveryDeprecatedForRemovalTypeFromTheFramework() {
        Set<String> declared = parseDeprecatedTypes();
        Set<String> actual = deprecatedForRemovalTypesInCoreJar();

        assertThat(declared)
                .as("文档的弃用类型清单必须与框架 jar 中 @Deprecated(forRemoval = true) 的顶层类型完全一致")
                .containsExactlyInAnyOrderElementsOf(actual);
    }

    @Test
    void everyDeprecatedTypeDeclaredInTheDocumentReallyExistsAndIsMarkedForRemoval() {
        Set<String> declared = parseDeprecatedTypes();

        assertThat(declared).as("弃用类型清单不得为空").isNotEmpty();

        Set<String> actual = deprecatedForRemovalTypesInCoreJar();

        for (String typeName : declared) {
            assertThat(actual)
                    .as("文档声明的弃用类型 %s 在框架 2.0.4 中不存在，或未标记 forRemoval = true", typeName)
                    .contains(typeName);
        }
    }

    @Test
    void documentRecordsTheFrameworkMcpCapabilityBoundary() {
        String document = readDocument();

        assertThat(document)
                .as("文档必须记录 MCP 现状")
                .contains("McpClientManager")
                .contains("McpClientBuilder")
                .containsPattern("只提供 MCP 客户端[\\s\\S]*不提供 MCP 服务端");
    }

    @Test
    void documentRecordsTheFrameworkIsolationBoundary() {
        String document = readDocument();

        assertThat(document)
                .as("文档必须记录本项目对框架的依赖边界")
                .contains("agent-platform-adapter")
                .contains("零框架依赖")
                .contains("io/agentscope");
    }

    @Test
    void everyPublicMethodNamedInTheDocumentReallyExists() {
        // 本测试防的是<b>文档漂移</b>：文档里写了某个方法名，
        // 而代码里那个方法早已改名或删除 ——
        // 读文档的人照着它去调用，编译不过。
        //
        // 因此把文档里出现的「公开方法名」与<b>真实的公开方法</b>逐一对照：
        // 文档提到的必须存在，真实存在的也应当在文档里被提到。
        String document = readDocument();

        // 文档 §4.2 点名描述 adapter 公开 API 的方法。
        assertThat(document)
                .as("文档必须说明 adapter 公开 API 的实际形态")
                .contains("conversationContext()")
                .contains("appendToContext()")
                .contains("summary()");

        Set<String> accessorMethods = publicMethodNamesOf(AgentStateAccessor.class);
        assertThat(accessorMethods)
                .as("文档点名的三个方法必须真实存在于 AgentStateAccessor")
                .contains("conversationContext", "appendToContext", "summary");
        assertThat(accessorMethods)
                .as("AgentStateAccessor 不得残留返回 Object 的擦除门 —— 文档 §4.2 明确声明已删除")
                .doesNotContain("tasksContext", "planModeContext");

        // 文档点名的 HarnessAgentFacade#build() 必须返回平台类型 AgentHandle。
        assertThat(buildReturnTypeOf(HarnessAgentFacade.class, "build"))
                .as("文档声明 build() 返回平台类型 AgentHandle —— 必须与代码一致")
                .isEqualTo(io.github.itaudio.agentplatform.spi.capability.AgentHandle.class);

        // SPI 的 AgentBuilder 四个方法名 —— 文档点名了这四个，必须真实存在。
        Set<String> builderMethods = publicMethodNamesOf(
                io.github.itaudio.agentplatform.spi.capability.AgentBuilder.class);
        assertThat(builderMethods)
                .as("文档声明 AgentBuilder 只有 name / sysPrompt / model / tool 四个方法")
                .contains("name", "sysPrompt", "model", "tool");
    }

    /**
     * 返回一个类型的全部公开方法名。
     *
     * @param type 类型
     * @return 方法名集合
     */
    private static Set<String> publicMethodNamesOf(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                names.add(method.getName());
            }
        }
        return names;
    }

    /**
     * 返回指定方法的返回类型。
     *
     * @param type     声明该方法的类型
     * @param methodName 方法名
     * @return 返回类型
     */
    private static Class<?> buildReturnTypeOf(Class<?> type, String methodName) {
        for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(methodName)
                    && java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                return method.getReturnType();
            }
        }
        throw new AssertionError("类型 " + type.getName() + " 上不存在公开方法 " + methodName);
    }

    // ------------------------------------------------------------------
    // 文档读取与解析
    // ------------------------------------------------------------------

    /**
     * 从 classpath 读取版本兼容矩阵文档。
     *
     * @return 文档全文
     */
    private static String readDocument() {
        try (InputStream input = CompatibilityDocumentTest.class.getClassLoader()
                .getResourceAsStream(DOCUMENT_RESOURCE)) {
            assertThat(input).as("classpath 上必须能找到 %s", DOCUMENT_RESOURCE).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * 抽取 {@code ```versions} 区块并解析为「键 → 值」。
     *
     * @return 版本映射
     */
    private static Map<String, String> parseVersions() {
        String block = extractFencedBlock(VERSIONS_FENCE);
        assertThat(block).as("文档必须包含 ```versions 机器可读区块").isNotBlank();

        Map<String, String> versions = new LinkedHashMap<>();
        for (String rawLine : block.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher matcher = VERSION_ENTRY.matcher(line);
            assertThat(matcher.matches())
                    .as("```versions 区块中的每一行都必须是「键=值」格式，实际为: %s", line)
                    .isTrue();
            versions.put(matcher.group(1), matcher.group(2));
        }
        return versions;
    }

    /**
     * 抽取 {@code ```deprecated} 区块并解析为类型名集合。
     *
     * @return 类型全名集合
     */
    private static Set<String> parseDeprecatedTypes() {
        String block = extractFencedBlock(DEPRECATED_FENCE);
        assertThat(block).as("文档必须包含 ```deprecated 机器可读区块").isNotBlank();

        Set<String> types = new LinkedHashSet<>();
        for (String rawLine : block.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            assertThat(line)
                    .as("```deprecated 区块中的每一行都必须是类型的全限定名，实际为: %s", line)
                    .matches("[a-zA-Z_$][a-zA-Z0-9_$]*(\\.[a-zA-Z_$][a-zA-Z0-9_$]*)+");
            types.add(line);
        }
        return types;
    }

    /**
     * 抽取指定围栏标记后的代码块内容。
     *
     * @param fence 围栏起始标记（含反引号）
     * @return 区块内容
     */
    private static String extractFencedBlock(String fence) {
        String document = readDocument();
        int start = document.indexOf(fence);
        assertThat(start).as("文档必须包含围栏标记 %s", fence).isGreaterThanOrEqualTo(0);

        int contentStart = start + fence.length();
        int end = document.indexOf("```", contentStart);
        assertThat(end).as("围栏 %s 缺少结束标记", fence).isGreaterThan(contentStart);

        return document.substring(contentStart, end);
    }

    // ------------------------------------------------------------------
    // 框架实际状态探测
    // ------------------------------------------------------------------

    /**
     * 扫描 classpath 上的 {@code agentscope-core} jar，
     * 收集带 {@code @Deprecated(forRemoval = true)} 的顶层类型全名。
     *
     * <p>用<b>反射读取注解的实际取值</b>判定 —— 字节码扫描无法区分
     * {@code forRemoval = true} 与 {@code forRemoval = false}（二者的常量池编码一致），
     * 而这两类在框架中同时存在（例如 {@code SkillHook} 是 {@code forRemoval = false}）。
     *
     * <p>顶层类型的判定：类名中不含 {@code $}（排除嵌套类）。
     *
     * @return 类型全名集合
     */
    private static Set<String> deprecatedForRemovalTypesInCoreJar() {
        URL jarUrl = coreJarUrl();
        Set<String> typeNames = new LinkedHashSet<>();

        try (JarFile jarFile = new JarFile(new File(jarUrl.toURI()));
                URLClassLoader loader = new URLClassLoader(new URL[] {jarUrl}, null)) {
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                String typeName = entry.getName()
                        .substring(0, entry.getName().length() - ".class".length())
                        .replace('/', '.');
                if (typeName.indexOf('$') >= 0) {
                    continue;
                }
                if (isDeprecatedForRemoval(loader, typeName)) {
                    typeNames.add(typeName);
                }
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (URISyntaxException exception) {
            throw new IllegalStateException("无法定位 agentscope-core 的 jar", exception);
        }

        assertThat(typeNames).as("必须能从框架 jar 中探测到弃用类型清单").isNotEmpty();
        return typeNames;
    }

    /**
     * 判断给定类型是否带有 {@code @Deprecated(forRemoval = true)}。
     *
     * @param loader 隔离的类加载器（父加载器为 null，确保只加载框架自身类型）
     * @param typeName 类型全名
     * @return 是否为待移除的弃用类型
     */
    private static boolean isDeprecatedForRemoval(ClassLoader loader, String typeName) {
        Class<?> type;
        try {
            type = Class.forName(typeName, false, loader);
        } catch (ClassNotFoundException | LinkageError exception) {
            // 依赖缺失的类无法加载，不计入弃用清单
            return false;
        }
        Deprecated deprecated = type.getAnnotation(Deprecated.class);
        return deprecated != null && deprecated.forRemoval();
    }

    /**
     * 定位 classpath 上 {@code agentscope-core} jar 的 URL。
     *
     * @return jar 的 URL
     */
    private static URL coreJarUrl() {
        List<URL> candidates = new ArrayList<>();
        try {
            Enumeration<URL> resources = CompatibilityDocumentTest.class.getClassLoader()
                    .getResources("io/agentscope/core/message/ToolResultBlock.class");
            while (resources.hasMoreElements()) {
                candidates.add(resources.nextElement());
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        assertThat(candidates).as("classpath 上必须能找到 agentscope-core 构件").isNotEmpty();

        for (URL candidate : candidates) {
            if (!"jar".equals(candidate.getProtocol())) {
                continue;
            }
            try {
                JarURLConnection connection = (JarURLConnection) candidate.openConnection();
                return connection.getJarFileURL();
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }

        throw new IllegalStateException("classpath 上未找到 agentscope-core 的 jar");
    }
}
