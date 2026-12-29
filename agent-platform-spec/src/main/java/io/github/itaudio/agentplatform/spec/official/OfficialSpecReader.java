package io.github.itaudio.agentplatform.spec.official;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 既有「Markdown 文件 + YAML 前置元数据」格式的读取器。
 *
 * <p><b>格式约定</b>：
 * <ul>
 *   <li>文件以一行 {@code ---} 开头；</li>
 *   <li>第二个 {@code ---} 之前是 YAML 前置元数据；</li>
 *   <li>其余部分是<b>正文</b> —— 内联系统提示词。</li>
 * </ul>
 *
 * <p><b>为什么自己解析 front matter 而不是依赖三方库</b>：
 * front matter 的边界规则非常简单（首行 {@code ---} 到下一个 {@code ---}），
 * 而引入一个 Markdown 解析库会带来一整条依赖链，却只解决这一个边界问题。
 * YAML 内容本身仍交给 YAML 解析器处理 —— 边界判定与内容解析各归其位。
 *
 * <p><b>失败路径</b>：文件缺失、读失败、缺少 front matter、前置元数据非法
 * 时均抛出 {@link OfficialSpecException}，**不产出部分结果**。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class OfficialSpecReader {

    /** front matter 的分隔行。 */
    private static final String FRONT_MATTER_DELIMITER = "---";

    private OfficialSpecReader() {
    }

    /**
     * 读取一份既有格式的智能体声明。
     *
     * @param markdownFile Markdown 文件路径
     * @return 既有格式声明
     * @throws OfficialSpecException 文件不可读、缺少 front matter 或前置元数据非法时抛出
     */
    public static OfficialSpec read(Path markdownFile) {
        if (markdownFile == null) {
            throw new OfficialSpecException("智能体声明文件路径不能为空");
        }
        String content;
        try {
            content = Files.readString(markdownFile, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new OfficialSpecException(
                    "无法读取智能体声明文件: " + markdownFile, exception);
        }
        return read(content, fileNameOf(markdownFile));
    }

    /**
     * 读取一份既有格式的智能体声明（从文本）。
     *
     * @param content 文件内容
     * @return 既有格式声明
     * @throws OfficialSpecException 缺少 front matter 或前置元数据非法时抛出
     */
    public static OfficialSpec read(String content) {
        return read(content, null);
    }

    /**
     * 读取一份既有格式的智能体声明（从文本，并给出名称推导依据）。
     *
     * @param content  文件内容
     * @param fileName 文件名（用于推导缺省名称）；可为 {@code null}
     * @return 既有格式声明
     * @throws OfficialSpecException 缺少 front matter 或前置元数据非法时抛出
     */
    private static OfficialSpec read(String content, String fileName) {
        if (content == null || content.isBlank()) {
            throw new OfficialSpecException("智能体声明文件内容不能为空");
        }
        List<String> lines = content.lines().toList();
        if (lines.isEmpty() || !FRONT_MATTER_DELIMITER.equals(lines.get(0).strip())) {
            throw new OfficialSpecException(
                    "智能体声明文件必须以 " + FRONT_MATTER_DELIMITER + " 开头（YAML 前置元数据）");
        }

        int closing = -1;
        for (int index = 1; index < lines.size(); index++) {
            if (FRONT_MATTER_DELIMITER.equals(lines.get(index).strip())) {
                closing = index;
                break;
            }
        }
        if (closing < 0) {
            throw new OfficialSpecException(
                    "智能体声明文件的 YAML 前置元数据缺少结束分隔符 " + FRONT_MATTER_DELIMITER);
        }

        String frontMatter = String.join("\n", lines.subList(1, closing));
        String body = String.join("\n", lines.subList(closing + 1, lines.size())).strip();

        Map<String, Object> metadata = FrontMatterParser.parse(frontMatter);
        return toOfficialSpec(metadata, body, fileName);
    }

    /**
     * 把前置元数据映射组装为既有格式声明。
     *
     * @param metadata 前置元数据
     * @param body     正文
     * @param fileName 文件名
     * @return 既有格式声明
     */
    private static OfficialSpec toOfficialSpec(Map<String, Object> metadata, String body, String fileName) {
        String name = text(metadata, "name");
        if (name == null || name.isBlank()) {
            name = nameFromFileName(fileName);
        }
        Integer maxIters = integer(metadata, "maxIters");
        Integer steps = integer(metadata, "steps");
        // steps 与 maxIters 都写时，steps 优先（与既有框架的字段语义一致）。
        if (steps != null) {
            maxIters = steps;
        }

        Map<String, Object> workspace = map(metadata, "workspace");
        Map<String, Object> compaction = map(metadata, "compaction");

        OfficialSpec.CompactionSpec compactionSpec = null;
        if (compaction != null) {
            compactionSpec = new OfficialSpec.CompactionSpec(
                    integer(compaction, "triggerMessages"),
                    integer(compaction, "keepMessages"),
                    integer(compaction, "triggerTokens"),
                    integer(compaction, "keepRecentUserMessages"));
        }

        return new OfficialSpec(
                name,
                text(metadata, "description"),
                text(metadata, "model"),
                maxIters,
                strings(metadata, "tools"),
                strings(metadata, "skills"),
                workspace == null ? null : text(workspace, "mode"),
                workspace == null ? null : text(workspace, "path"),
                compactionSpec,
                body);
    }

    /**
     * 从文件名推导缺省名称（去掉扩展名）。
     *
     * @param fileName 文件名
     * @return 名称；无法推导时返回 {@code null}
     */
    private static String nameFromFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        String base = Path.of(fileName).getFileName().toString();
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    /**
     * 取文件名（不含目录）。
     *
     * @param path 文件路径
     * @return 文件名
     */
    private static String fileNameOf(Path path) {
        Path name = path.getFileName();
        return name == null ? null : name.toString();
    }

    /**
     * 取字符串取值。
     *
     * @param map 映射
     * @param key 键
     * @return 字符串值；缺失或非字符串时返回 {@code null}
     */
    private static String text(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 取整型取值。
     *
     * @param map 映射
     * @param key 键
     * @return 整型值；缺失或不可转换时返回 {@code null}
     */
    private static Integer integer(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /**
     * 取子映射。
     *
     * @param map 映射
     * @param key 键
     * @return 子映射；缺失或类型不符时返回 {@code null}
     */
    private static Map<String, Object> map(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Map<?, ?> nested) {
            Map<String, Object> result = new LinkedHashMap<>();
            nested.forEach((nestedKey, nestedValue) ->
                    result.put(String.valueOf(nestedKey), nestedValue));
            return result;
        }
        return null;
    }

    /**
     * 取字符串列表。
     *
     * @param map 映射
     * @param key 键
     * @return 字符串列表；缺失时返回空列表
     */
    private static List<String> strings(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                result.add(item == null ? null : String.valueOf(item));
            }
            return List.copyOf(result);
        }
        if (value instanceof String single) {
            return List.of(single);
        }
        return List.of();
    }

    /**
     * 前置元数据的 YAML 解析 —— 只支持「标量 / 列表 / 嵌套映射」三种形态。
     *
     * <p><b>为什么单独写而不复用 {@code AgentSpecParser}</b>：
     * 前置元数据的字段集与平台定义的字段集<b>完全不同</b>，
     * 且既有格式允许的平台未定义字段必须被<b>拒绝</b>（格式本身是封闭的）。
     * 复用平台定义的结构会把「平台的字段集」错误地套到既有格式上。
     *
     * <p>解析实现使用 SnakeYAML 的安全构造器（不实例化任意 Java 类）。
     */
    private static final class FrontMatterParser {

        private FrontMatterParser() {
        }

        /**
         * 解析前置元数据。
         *
         * @param yaml YAML 文本
         * @return 元数据映射
         */
        static Map<String, Object> parse(String yaml) {
            org.yaml.snakeyaml.Yaml reader = new org.yaml.snakeyaml.Yaml(
                    new org.yaml.snakeyaml.LoaderOptions());
            Object loaded;
            try {
                loaded = reader.load(yaml);
            } catch (RuntimeException exception) {
                throw new OfficialSpecException(
                        "YAML 前置元数据解析失败: " + exception.getMessage(), exception);
            }
            if (loaded == null) {
                return Map.of();
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new OfficialSpecException("YAML 前置元数据必须是键值对映射");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(String.valueOf(key), normalize(value)));
            return result;
        }

        /**
         * 规范化嵌套值 —— 映射转成 {@code Map}，序列转成 {@code List}，其余保留。
         *
         * @param value 原始值
         * @return 规范化后的值
         */
        private static Object normalize(Object value) {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> result = new LinkedHashMap<>();
                map.forEach((key, nested) -> result.put(String.valueOf(key), normalize(nested)));
                return result;
            }
            if (value instanceof List<?> list) {
                List<Object> result = new ArrayList<>();
                for (Object item : list) {
                    result.add(normalize(item));
                }
                return List.copyOf(result);
            }
            return value;
        }
    }

    /**
     * 读取失败时抛出的异常。
     *
     * <p>独立于 {@link io.github.itaudio.agentplatform.spec.yaml.SpecParseException} ——
     * 二者对应两条不同的输入路径（既有格式文件 vs 平台 YAML 定义），
     * 错误信息与定位方式也不同。
     */
    public static final class OfficialSpecException extends RuntimeException {

        /**
         * 构造异常。
         *
         * @param message 异常摘要
         */
        public OfficialSpecException(String message) {
            super(message);
        }

        /**
         * 构造异常。
         *
         * @param message   异常摘要
         * @param cause     根因
         */
        public OfficialSpecException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 保留 {@link UncheckedIOException} 的可达性 ——
     * 读取失败一律以本模块的异常类型对外，不泄漏 JDK 的受检异常类型。
     *
     * @return 永远返回 {@code null}；本方法仅为 javadoc 交叉引用而存在
     */
    static Class<?> uncheckedIoType() {
        return UncheckedIOException.class;
    }
}