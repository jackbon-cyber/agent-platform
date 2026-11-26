package io.github.itaudio.agentplatform.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 版本锚点的实际取值解析器。
 *
 * <p><b>核心原则</b>：断言的是「文档写的 == 构建实际用的」，
 * 而不是「文档写的 == 某个 POM 里声明的」。
 *
 * <p>两者在 JUnit 上有本质区别：
 * {@code agentscope-dependencies-bom} 内部管理的是 {@code junit-jupiter.version = 6.0.2}，
 * 而本项目在父 POM 中<b>显式覆盖</b>为 {@code 5.10.5}。
 * 断言 BOM 属性会得出「文档写错了」的假结论；
 * 断言实际生效的构件版本才是真的。
 *
 * <p>因此本类按「实际生效来源」分三档：
 * <ol>
 *   <li><b>构件本身</b>（junit-jupiter / assertj / jackson / opentelemetry）：
 *       读该构件 jar 在 classpath 上的 manifest —— 这就是构建真正用的那个 jar，
 *       天然反映了父 POM 的覆盖结果；</li>
 *   <li><b>JVM</b>（java）：读 {@link Runtime#version()}；</li>
 *   <li><b>仅由 BOM / 父 POM 管理、本模块 classpath 上无对应构件</b>
 *       （spring-boot / pgvector）：解析对应的 POM 属性。</li>
 * </ol>
 *
 * <p>所有定位均<b>不依赖当前工作目录</b>：
 * 模块根目录由测试类自身的 class 文件位置反推，
 * 本地仓库根目录由 framework jar 的路径反推。
 */
final class EffectiveVersions {

    /** 父 POM 中 spring-boot 版本的属性名。 */
    private static final String SPRING_BOOT_PROPERTY = "spring-boot.version";

    /** agentscope BOM 中 pgvector 版本的属性名。 */
    private static final String PGVECTOR_PROPERTY = "pgvector.version";

    /** POM 属性匹配模式。 */
    private static final Pattern PROPERTY_PATTERN =
            Pattern.compile("<([A-Za-z0-9._-]+)>([^<]+)</\\1>");

    private EffectiveVersions() {
    }

    /**
     * 读取 classpath 上某构件 jar 的实现版本。
     *
     * <p>优先取 {@code Implementation-Version}，缺失时回退 {@code Bundle-Version}
     * 与 {@code Specification-Version}。
     *
     * @param anchorClass 该构件内的锚点类
     * @return 版本号；读不到时为 {@code null}
     */
    static String artifactVersion(Class<?> anchorClass) {
        URL location = anchorClass.getProtectionDomain().getCodeSource().getLocation();
        String path = location.toString();
        int separator = path.indexOf("!/");
        if (separator < 0) {
            // class 文件所在目录就是 jar 本身（非 jar: URL）
            return readManifestVersion(toPath(location));
        }
        String jarPath = path.substring(path.indexOf("file:") + "file:".length(), separator);
        return readManifestVersion(Path.of(URI.create("file:" + jarPath)));
    }

    /**
     * 把 {@code file:} URL 转为文件系统路径。
     *
     * <p>不能直接用 {@code Path.of(location.getPath())}：Windows 下会得到
     * {@code /d:/tools/...} 这种带前导斜杠的非法路径。
     *
     * @param url 文件 URL
     * @return 文件系统路径
     */
    private static Path toPath(URL url) {
        try {
            return Path.of(url.toURI());
        } catch (Exception exception) {
            throw new IllegalStateException("无法解析路径: " + url, exception);
        }
    }

    /**
     * 读取指定 jar 的 manifest 版本。
     *
     * @param jarPath jar 路径
     * @return 版本号；读不到时为 {@code null}
     */
    private static String readManifestVersion(Path jarPath) {
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath.toFile())) {
            Manifest manifest = jar.getManifest();
            if (manifest == null) {
                return null;
            }
            Attributes attributes = manifest.getMainAttributes();
            for (String key : new String[] {"Implementation-Version", "Bundle-Version", "Specification-Version"}) {
                String value = attributes.getValue(key);
                if (value != null && !value.isBlank()) {
                    return value.trim();
                }
            }
            return null;
        } catch (IOException exception) {
            return null;
        }
    }

    /**
     * 读取父 POM 中指定属性的值。
     *
     * @param propertyName 属性名
     * @return 属性值；读不到时为 {@code null}
     */
    static String parentPomProperty(String propertyName) {
        Path parentPom = moduleRoot().resolve("..").resolve("pom.xml").normalize();
        if (!Files.isRegularFile(parentPom)) {
            return null;
        }
        return pomProperty(parentPom, propertyName);
    }

    /**
     * 读取 agentscope BOM 中指定属性的值。
     *
     * <p>BOM POM 由 framework jar 的位置反推本地仓库根目录后定位：
     * {@code <repo>/io/agentscope/agentscope-core/<version>/agentscope-core-<version>.jar}
     * 上溯 4 级即仓库根。
     *
     * @param propertyName 属性名
     * @return 属性值；读不到时为 {@code null}
     */
    static String agentscopeBomProperty(String propertyName) {
        Path coreJar = frameworkCoreJar();
        if (coreJar == null) {
            return null;
        }
        Path versionDirectory = coreJar.getParent();
        if (versionDirectory == null) {
            return null;
        }
        String version = versionDirectory.getFileName().toString();
        Path repositoryRoot = versionDirectory.getParent().getParent().getParent().getParent();
        Path bomPom = repositoryRoot.resolve("io/agentscope/agentscope-dependencies-bom")
                .resolve(version)
                .resolve("agentscope-dependencies-bom-" + version + ".pom");
        if (!Files.isRegularFile(bomPom)) {
            return null;
        }
        return pomProperty(bomPom, propertyName);
    }

    /**
     * 解析 POM 中指定属性的值。
     *
     * @param pomPath POM 路径
     * @param propertyName 属性名
     * @return 属性值；读不到时为 {@code null}
     */
    private static String pomProperty(Path pomPath, String propertyName) {
        String text;
        try (InputStream input = Files.newInputStream(pomPath)) {
            text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            return null;
        }
        Matcher matcher = PROPERTY_PATTERN.matcher(text);
        while (matcher.find()) {
            if (matcher.group(1).equals(propertyName)) {
                return matcher.group(2).trim();
            }
        }
        return null;
    }

    /**
     * 返回本模块的根目录。
     *
     * <p>由测试类自身的 class 文件位置反推：{@code <module>/target/test-classes/...}
     * 上溯两级即模块根。**不依赖当前工作目录**。
     *
     * @return 模块根目录
     */
    static Path moduleRoot() {
        URL location = CompatibilityDocumentTest.class.getProtectionDomain()
                .getCodeSource().getLocation();
        return toPath(location).getParent().getParent();
    }

    /**
     * 返回 framework core jar 的路径。
     *
     * @return jar 路径；定位不到时为 {@code null}
     */
    private static Path frameworkCoreJar() {
        URL location = io.agentscope.core.message.ToolResultBlock.class.getProtectionDomain()
                .getCodeSource().getLocation();
        return toPath(location);
    }

    /**
     * 返回 spring-boot 的实际生效版本（父 POM 属性，即 BOM 导入版本）。
     *
     * @return 版本号
     */
    static String springBootVersion() {
        return parentPomProperty(SPRING_BOOT_PROPERTY);
    }

    /**
     * 返回 pgvector 的实际生效版本（agentscope BOM 属性）。
     *
     * @return 版本号
     */
    static String pgvectorVersion() {
        return agentscopeBomProperty(PGVECTOR_PROPERTY);
    }
}
