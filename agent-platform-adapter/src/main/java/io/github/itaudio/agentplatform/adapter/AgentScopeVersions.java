package io.github.itaudio.agentplatform.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Enumeration;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * AgentScope 框架版本探测。
 *
 * <p>版本号优先取自框架构件自身 jar 的 manifest（{@code Implementation-Version} 属性），
 * 该属性由 AgentScope 的构建脚本写入，值形如 {@code 2.0.4}。
 *
 * <p>取不到时的回落顺序：
 * <ol>
 *   <li>包的实现版本（{@link Package#getImplementationVersion()}）；</li>
 *   <li>占位值 {@code unknown}。</li>
 * </ol>
 *
 * <p>本类保证<b>绝不抛异常</b>：从 class 目录运行（无 jar、无 manifest）时
 * 回落为占位值而不是失败。
 */
public final class AgentScopeVersions {

    /** 版本读取失败时的占位值。 */
    private static final String UNKNOWN_VERSION = "unknown";

    /** manifest 中的实现版本属性名。 */
    private static final String IMPLEMENTATION_VERSION = "Implementation-Version";

    /** harness 构件所在包。 */
    private static final String HARNESS_PACKAGE = "io.agentscope.harness.agent";

    /** core 构件所在包。 */
    private static final String CORE_PACKAGE = "io.agentscope.core.message";

    /** 框架构件的 jar 名，作为 classpath 扫描的兜底定位依据。 */
    private static final String HARNESS_JAR_PREFIX = "agentscope-harness";

    private AgentScopeVersions() {
    }

    /**
     * 返回 AgentScope harness 的版本。
     *
     * @return 版本号；无法探测时为 {@code unknown}
     */
    public static String harnessVersion() {
        return versionOf(HARNESS_PACKAGE, HARNESS_JAR_PREFIX);
    }

    /**
     * 返回 AgentScope core 的版本。
     *
     * @return 版本号；无法探测时为 {@code unknown}
     */
    public static String coreVersion() {
        return versionOf(CORE_PACKAGE, "agentscope-core");
    }

    /**
     * 探测指定包所属构件的版本。
     *
     * @param packageName 目标类所在的包名
     * @return 版本号；无法探测时为 {@code unknown}
     */
    public static String versionOf(String packageName) {
        return versionOf(packageName, null);
    }

    /**
     * 探测指定包所属构件的版本。
     *
     * @param packageName 目标类所在的包名
     * @param jarNamePrefix 构件 jar 名前缀；为空时只按包名定位
     * @return 版本号；无法探测时为 {@code unknown}
     */
    private static String versionOf(String packageName, String jarNamePrefix) {
        if (packageName == null || packageName.isBlank()) {
            return UNKNOWN_VERSION;
        }

        Package target = Package.getPackage(packageName);
        String implementationVersion = target == null ? null : target.getImplementationVersion();
        if (implementationVersion != null && !implementationVersion.isBlank()) {
            return implementationVersion;
        }

        String manifestVersion = manifestVersionOf(packageName, jarNamePrefix);
        return manifestVersion == null ? UNKNOWN_VERSION : manifestVersion;
    }

    /**
     * 从承载目标类的 jar 的 manifest 中读取实现版本。
     *
     * <p>定位方式：先由目标包推导类的资源 URL（含 {@code jar:file:...!/...} 形式），
     * 由此得到 jar 文件路径并读取其 manifest；若目标包以 class 目录形式存在
     * （从 classes 目录运行的场景），再按 jar 名前缀在 classpath 上兜底扫描。
     *
     * @param packageName 目标类所在的包名
     * @param jarNamePrefix 构件 jar 名前缀，可为空
     * @return 实现版本；读取不到时为 {@code null}
     */
    private static String manifestVersionOf(String packageName, String jarNamePrefix) {
        String fromPackage = manifestVersionOfPackage(packageName);
        if (fromPackage != null) {
            return fromPackage;
        }
        return jarNamePrefix == null ? null : manifestVersionOfJarPrefix(jarNamePrefix);
    }

    /**
     * 由目标包定位其所属 jar 并读取 manifest 的实现版本。
     *
     * @param packageName 目标类所在的包名
     * @return 实现版本；读取不到时为 {@code null}
     */
    private static String manifestVersionOfPackage(String packageName) {
        // 取包内的任意一个已知类作为定位锚点（用数组类型本身即可，无需真实类存在）。
        String anchor = packageName + ".ManifestAnchor";
        URL resource = AgentScopeVersions.class.getClassLoader().getResource(anchor.replace('.', '/') + ".class");
        if (resource == null) {
            return null;
        }
        String path = resource.toString();
        int separator = path.indexOf("!/");
        if (separator < 0) {
            return null;
        }
        String jarPath = path.substring(path.indexOf("file:") + "file:".length(), separator);
        try {
            return readImplementationVersion(jarPath);
        } catch (IOException exception) {
            return null;
        }
    }

    /**
     * 按 jar 名前缀在 classpath 上扫描并读取 manifest 的实现版本。
     *
     * @param jarNamePrefix jar 名前缀
     * @return 实现版本；读取不到时为 {@code null}
     */
    private static String manifestVersionOfJarPrefix(String jarNamePrefix) {
        try {
            Enumeration<URL> resources = AgentScopeVersions.class.getClassLoader().getResources("META-INF/MANIFEST.MF");
            while (resources.hasMoreElements()) {
                URL resource = resources.nextElement();
                if (!resource.toString().contains(jarNamePrefix)) {
                    continue;
                }
                try (InputStream input = resource.openStream()) {
                    Manifest manifest = new Manifest(input);
                    String version = manifest.getMainAttributes().getValue(IMPLEMENTATION_VERSION);
                    if (version != null && !version.isBlank()) {
                        return version;
                    }
                }
            }
        } catch (IOException exception) {
            return null;
        }
        return null;
    }

    /**
     * 读取指定 jar 的 manifest 实现版本。
     *
     * @param jarPath jar 文件路径
     * @return 实现版本；读取不到时为 {@code null}
     * @throws IOException 打开 jar 失败时抛出
     */
    private static String readImplementationVersion(String jarPath) throws IOException {
        try (JarFile jarFile = new JarFile(jarPath)) {
            Manifest manifest = jarFile.getManifest();
            if (manifest == null) {
                return null;
            }
            Attributes attributes = manifest.getMainAttributes();
            String version = attributes.getValue(IMPLEMENTATION_VERSION);
            return version == null || version.isBlank() ? null : version;
        }
    }
}
