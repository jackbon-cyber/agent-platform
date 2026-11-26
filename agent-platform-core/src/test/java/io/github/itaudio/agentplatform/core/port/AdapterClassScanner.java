package io.github.itaudio.agentplatform.core.port;

import java.io.File;
import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 类路径扫描器 —— 扫描指定包前缀下的全部类。
 *
 * <p><b>为什么需要它</b>：
 * 端口实现清单需要与「适配层实际存在的实现」双向核对 ——
 * 清单漏登记的实现会「永远装不上」，清单多登记的实现「根本不存在」。
 * 只有把适配层真实存在的类全扫出来，才能做这个核对。
 *
 * <p><b>为什么自己实现而不用类库</b>：
 * 引入 ClassGraph / Reflections 之类会给 core 的<b>测试</b>作用域新增依赖。
 * 而本扫描器只需「列目录 + 列 jar 条目」，JDK 自带的 API 已经足够 ——
 * 为一个测试辅助工具引入新依赖不划算。
 *
 * <p><b>零第三方依赖</b>：本类只用 JDK 类型。
 */
final class AdapterClassScanner {

    /** 类文件后缀。 */
    private static final String CLASS_SUFFIX = ".class";

    /** 包路径分隔符 —— 类名中的 {@code .}。 */
    private static final String PACKAGE_SEPARATOR = ".";

    /** 资源路径分隔符 —— 文件系统中的 {@code /}。 */
    private static final String RESOURCE_SEPARATOR = "/";

    private AdapterClassScanner() {
    }

    /**
     * 扫描指定包前缀下的全部顶层类。
     *
     * @param packagePrefix 包前缀（如 {@code io.github.itaudio.agentplatform.adapter}）
     * @return 类清单；扫描不到任何内容时返回空列表
     */
    static List<Class<?>> scan(String packagePrefix) {
        List<Class<?>> classes = new ArrayList<>();
        String packagePath = packagePrefix.replace(PACKAGE_SEPARATOR, RESOURCE_SEPARATOR);
        try {
            Enumeration<URL> resources = Thread.currentThread()
                    .getContextClassLoader()
                    .getResources(packagePath);
            while (resources.hasMoreElements()) {
                URL resource = resources.nextElement();
                if ("file".equals(resource.getProtocol())) {
                    scanDirectory(new File(URI.create(resource.toString())), packagePrefix, classes);
                } else if ("jar".equals(resource.getProtocol())) {
                    scanJar(resource, packagePath, packagePrefix, classes);
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("扫描适配层实现类失败: " + exception.getMessage(), exception);
        }
        return classes;
    }

    /**
     * 扫描目录下的类。
     *
     * @param directory     目录
     * @param packagePrefix 包前缀
     * @param classes       类清单收集器
     */
    private static void scanDirectory(File directory, String packagePrefix, List<Class<?>> classes) {
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                scanDirectory(file, packagePrefix + PACKAGE_SEPARATOR + file.getName(), classes);
                continue;
            }
            if (!file.getName().endsWith(CLASS_SUFFIX)) {
                continue;
            }
            String simpleName = file.getName().substring(
                    0, file.getName().length() - CLASS_SUFFIX.length());
            loadClass(packagePrefix + PACKAGE_SEPARATOR + simpleName, classes);
        }
    }

    /**
     * 扫描 jar 包内的类。
     *
     * @param resource      jar 资源地址
     * @param packagePath   包路径
     * @param packagePrefix 包前缀
     * @param classes       类清单收集器
     * @throws IOException 读取 jar 失败时抛出
     */
    private static void scanJar(URL resource, String packagePath, String packagePrefix,
            List<Class<?>> classes) throws IOException {
        JarURLConnection connection = (JarURLConnection) resource.openConnection();
        try (JarFile jarFile = connection.getJarFile()) {
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith(packagePath) || !name.endsWith(CLASS_SUFFIX)) {
                    continue;
                }
                String className = name
                        .substring(0, name.length() - CLASS_SUFFIX.length())
                        .replace(RESOURCE_SEPARATOR, PACKAGE_SEPARATOR);
                loadClass(className, classes);
            }
        }
    }

    /**
     * 加载类并加入清单。
     *
     * <p><b>为什么跳过加载失败的类</b>：
     * 类路径上可能存在依赖缺失的类（可选依赖未启用）。
     * 那不是本守护要抓的问题 ——
     * 抓不到实现标识的实现，不是端口实现。
     *
     * @param className 类名
     * @param classes   类清单收集器
     */
    private static void loadClass(String className, List<Class<?>> classes) {
        try {
            classes.add(Class.forName(className, false,
                    Thread.currentThread().getContextClassLoader()));
        } catch (ClassNotFoundException | LinkageError ignored) {
            // 该类不在本测试的类路径上 —— 跳过，不影响其余实现的核对。
        }
    }

    /**
     * 判断类是否为可参与核对顶层类 —— 嵌套类不参与。
     *
     * @param candidate 候选类
     * @return 顶层类时为 {@code true}
     */
    static boolean isTopLevel(Class<?> candidate) {
        return !candidate.getName().contains("$");
    }

    /**
     * 判断路径是否为目录 —— 供调试使用。
     *
     * @param path 路径
     * @return 是目录时为 {@code true}
     */
    static boolean isDirectory(Path path) {
        return Files.isDirectory(path);
    }
}
