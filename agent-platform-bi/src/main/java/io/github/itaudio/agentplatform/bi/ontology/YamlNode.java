package io.github.itaudio.agentplatform.bi.ontology;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * 基于 SnakeYAML {@code compose} 的节点树 —— 保留「字段在文件第几行」。
 *
 * <p><b>为什么不用 {@code Yaml.load()} 直接拿 Map</b>：
 * {@code load()} 返回普通 Java 对象，<b>丢掉了行号</b>。
 * 而本体校验的每条问题都必须含「文件路径与行号」——
 * 没有节点树就只能给出一个没有定位信息的笼统报错，
 * 作者得在几十个定义里逐个找。
 *
 * <p><b>本类的来源</b>：
 * 移植自 {@code d:\myproject\ontology-core} 的
 * {@code com.example.border.ontology.loader.YamlTree}。
 * 移植理由是它是「严格 YAML 加载」的技术基础设施，与业务领域无关；
 * 而 {@code ontology-core} 的其余部分（口岸边检决策域的对象类型 / 关系类型 /
 * 动作类型 / 冻结参考）<b>不</b>适用于 BI 领域 ——
 * 且其父 POM {@code ontology-codegen-parent} 在本机不存在，
 * 无法作为 Maven 依赖引入（详见 ledger 的裁决 9）。
 *
 * <p>行号一律为 1 起始（SnakeYAML 的 {@code Mark#getLine()} 是 0 起始）。
 */
public final class YamlNode {

    /**
     * 节点种类。
     */
    public enum Kind {
        /** 标量。 */
        SCALAR,
        /** 序列。 */
        SEQ,
        /** 映射。 */
        MAP,
        /** 显式 null。 */
        NULL
    }

    /**
     * 映射项：键、值、键所在行号（1 起始）。
     *
     * @param key     键名
     * @param value   值节点
     * @param keyLine 键所在行号
     */
    public record Entry(String key, YamlNode value, int keyLine) {
    }

    /** 节点种类。 */
    private final Kind kind;

    /** 标量文本值。 */
    private final String scalar;

    /** 标量的强类型值（保留整数 / 布尔 / 字符串的区分）。 */
    private final Object value;

    /** 序列元素。 */
    private final List<YamlNode> items;

    /** 映射项。 */
    private final List<Entry> entries;

    /** 本节点所在行号（1 起始）。 */
    private final int line;

    /** 本节点所属的源文件。 */
    private final Path file;

    /**
     * 构造节点。
     *
     * @param kind    节点种类
     * @param scalar  标量文本
     * @param value   标量强类型值
     * @param items   序列元素
     * @param entries 映射项
     * @param line    行号
     * @param file    源文件
     */
    private YamlNode(
            Kind kind,
            String scalar,
            Object value,
            List<YamlNode> items,
            List<Entry> entries,
            int line,
            Path file) {
        this.kind = kind;
        this.scalar = scalar;
        this.value = value;
        this.items = items;
        this.entries = entries;
        this.line = line;
        this.file = file;
    }

    /**
     * 解析一个 YAML 文件。
     *
     * @param file 文件路径；不可为 {@code null}
     * @return 节点树；文件为空时返回 {@code null}
     * @throws OntologyLoadException 读取失败或 YAML 语法错误时抛出
     */
    public static YamlNode parse(Path file) {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Node node = new Yaml().compose(reader);
            if (node == null) {
                return null;
            }
            return convert(node, file);
        } catch (IOException exception) {
            throw new OntologyLoadException(
                    file.toAbsolutePath().normalize().toString(),
                    0,
                    "文件读取失败: " + exception.getMessage(),
                    exception);
        } catch (MarkedYAMLException exception) {
            // YAML 语法错误（括号没配对、缩进错位、引号未闭合……）。
            // SnakeYAML 抛的是自己的异常 —— 不拦住它，
            // 调用方拿到的就是「解析失败」而不是「第几行有问题」。
            int errorLine = 0;
            String problem = exception.getProblem();
            if (exception.getProblemMark() != null) {
                errorLine = exception.getProblemMark().getLine() + 1;
            }
            throw new OntologyLoadException(
                    file.toAbsolutePath().normalize().toString(),
                    errorLine,
                    "YAML 语法错误: " + (problem == null ? exception.getMessage() : problem),
                    exception);
        }
    }

    /**
     * 把 SnakeYAML 节点转换为本节点树。
     *
     * @param node SnakeYAML 节点
     * @param file 源文件
     * @return 本节点树
     */
    private static YamlNode convert(Node node, Path file) {
        int nodeLine = node.getStartMark().getLine() + 1;
        if (node instanceof MappingNode mapping) {
            List<Entry> mappedEntries = new ArrayList<>();
            for (NodeTuple tuple : mapping.getValue()) {
                Node keyNode = tuple.getKeyNode();
                String key = keyNode instanceof ScalarNode scalar
                        ? scalar.getValue()
                        : keyNode.toString();
                int keyLine = keyNode.getStartMark().getLine() + 1;
                mappedEntries.add(new Entry(key, convert(tuple.getValueNode(), file), keyLine));
            }
            return new YamlNode(Kind.MAP, null, null, null, mappedEntries, nodeLine, file);
        }
        if (node instanceof SequenceNode sequence) {
            List<YamlNode> sequenceItems = new ArrayList<>();
            for (Node child : sequence.getValue()) {
                sequenceItems.add(convert(child, file));
            }
            return new YamlNode(Kind.SEQ, null, null, sequenceItems, null, nodeLine, file);
        }
        if (node instanceof ScalarNode scalar) {
            if (Tag.NULL.equals(scalar.getTag())) {
                return new YamlNode(Kind.NULL, null, null, null, null, nodeLine, file);
            }
            return new YamlNode(
                    Kind.SCALAR, scalar.getValue(), typedScalar(scalar), null, null, nodeLine, file);
        }
        throw new IllegalStateException("不支持的 YAML 节点类型: " + node.getNodeId());
    }

    /**
     * 按 YAML 标签把标量转成强类型值。
     *
     * @param scalar 标量节点
     * @return 强类型值
     */
    private static Object typedScalar(ScalarNode scalar) {
        String raw = scalar.getValue();
        Tag tag = scalar.getTag();
        if (Tag.BOOL.equals(tag)) {
            return Boolean.parseBoolean(raw);
        }
        if (Tag.INT.equals(tag)) {
            try {
                return Integer.valueOf(raw);
            } catch (NumberFormatException exception) {
                return raw;
            }
        }
        if (Tag.FLOAT.equals(tag)) {
            try {
                return Double.valueOf(raw);
            } catch (NumberFormatException exception) {
                return raw;
            }
        }
        return raw;
    }

    /**
     * 取节点种类。
     *
     * @return 节点种类
     */
    public Kind kind() {
        return kind;
    }

    /**
     * 取标量文本值。
     *
     * @return 标量文本；非标量时返回 {@code null}
     */
    public String scalar() {
        return scalar;
    }

    /**
     * 取标量的强类型值（保留整数 / 布尔 / 字符串的区分）。
     *
     * @return 强类型值；非标量时返回 {@code null}
     */
    public Object value() {
        return value;
    }

    /**
     * 取序列元素。
     *
     * @return 序列元素；非序列时返回空列表
     */
    public List<YamlNode> items() {
        return items == null ? List.of() : items;
    }

    /**
     * 取映射项。
     *
     * @return 映射项；非映射时返回空列表
     */
    public List<Entry> entries() {
        return entries == null ? List.of() : entries;
    }

    /**
     * 取本节点所在行号。
     *
     * @return 行号（1 起始）
     */
    public int line() {
        return line;
    }

    /**
     * 判断本节点是否是映射。
     *
     * @return 是映射时为 {@code true}
     */
    public boolean isMap() {
        return kind == Kind.MAP;
    }

    /**
     * 判断本节点是否是序列。
     *
     * @return 是序列时为 {@code true}
     */
    public boolean isSeq() {
        return kind == Kind.SEQ;
    }

    /**
     * 判断本节点是否为显式 null。
     *
     * @return 是 null 时为 {@code true}
     */
    public boolean isNull() {
        return kind == Kind.NULL;
    }

    /**
     * 按键查找值节点。
     *
     * @param key 键名
     * @return 值节点；不存在或值为 null 时返回 {@code null}
     */
    public YamlNode get(String key) {
        for (Entry entry : entries()) {
            if (entry.key().equals(key)) {
                return entry.value().isNull() ? null : entry.value();
            }
        }
        return null;
    }

    /**
     * 按键查找值节点所在行号。
     *
     * @param key 键名
     * @return 键所在行号；不存在时返回本节点行号
     */
    public int lineOf(String key) {
        for (Entry entry : entries()) {
            if (entry.key().equals(key)) {
                return entry.keyLine();
            }
        }
        return line;
    }

    /**
     * 取映射项的键名列表。
     *
     * @return 键名列表；非映射时返回空列表
     */
    public List<String> keys() {
        List<String> keys = new ArrayList<>();
        for (Entry entry : entries()) {
            keys.add(entry.key());
        }
        return keys;
    }

    /**
     * 取本节点所在文件的名称提示。
     *
     * <p>仅用于错误信息里的定位提示（不含目录）——
     * 完整路径由调用方结合本体根目录渲染。
     *
     * @return 文件名提示；无来源文件时返回占位文本
     */
    public String fileNameHint() {
        return file == null ? "<未知文件>" : file.getFileName().toString();
    }
}
