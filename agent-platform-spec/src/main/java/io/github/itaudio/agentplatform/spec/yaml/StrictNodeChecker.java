package io.github.itaudio.agentplatform.spec.yaml;

import io.github.itaudio.agentplatform.spec.SpecViolation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * YAML 节点树的严格比对器 —— 把「节点树」按「字段结构」逐项核对。
 *
 * <p><b>本类只做「形状」层面的核对</b>：字段是否存在、字段名是否已知、
 * 取值的运行时类型是否与结构声明一致。语义层面的取值域校验
 * （枚举取值、数值范围、能力标识可识别性）由
 * {@link io.github.itaudio.agentplatform.spec.SpecValidator} 承担 ——
 * 两层各司其职，**不重复实现**同一套规则。
 *
 * <p><b>为什么形状核对与语义校验要分层</b>：
 * 语义校验需要领域知识（哪些能力标识合法、哪些枚举取值合法），
 * 而 {@code SpecValidator} 已经承载了它；若 YAML 层另起一套，
 * 两套规则必然漂移。形状层则只需要知道「这个字段叫什么、是什么类型」，
 * 这正是 {@link SpecStructure} 的职责。
 *
 * <p><b>位置信息</b>：每个违规项都带字段路径、行号与列号。
 */
final class StrictNodeChecker {

    /** 违规项收集器。 */
    private final List<SpecViolation> violations = new ArrayList<>();

    /**
     * 比对根节点。
     *
     * @param root 根节点
     * @return 全部违规项
     */
    List<SpecViolation> check(Node root) {
        if (root == null) {
            violations.add(new SpecViolation("", "YAML 内容为空", 1, 1));
            return List.copyOf(violations);
        }
        if (!(root instanceof MappingNode mapping)) {
            violations.add(new SpecViolation(
                    "", "YAML 定义的根节点必须是映射（键值对）", line(root), column(root)));
            return List.copyOf(violations);
        }
        checkMapping(mapping, SpecStructure.ROOT.children(), "");
        return List.copyOf(violations);
    }

    /**
     * 比对一个映射节点与其子字段结构。
     *
     * @param mapping   映射节点
     * @param expected  允许的子字段（键 → 结构）
     * @param path      当前字段路径前缀
     */
    private void checkMapping(MappingNode mapping, Map<String, SpecStructure.Field> expected, String path) {
        for (NodeTuple tuple : mapping.getValue()) {
            Node keyNode = tuple.getKeyNode();
            Node valueNode = tuple.getValueNode();
            String key = scalarText(keyNode);
            if (key == null) {
                violations.add(new SpecViolation(
                        path,
                        path + " 的键必须是标量字符串，不能是映射或序列",
                        line(keyNode),
                        column(keyNode)));
                continue;
            }
            String childPath = path.isEmpty() ? key : path + "." + key;
            SpecStructure.Field field = expected.get(key);
            if (field == null) {
                // 未知字段 —— 报出字段名与它的确切位置。
                violations.add(new SpecViolation(
                        childPath,
                        childPath + " 是未知字段，允许的字段: " + expected.keySet(),
                        line(keyNode),
                        column(keyNode)));
                continue;
            }
            checkValue(field, valueNode, childPath);
        }
        // 必填字段缺失 —— 位置指向父映射的起始处（缺失的位置没有精确到列）。
        for (Map.Entry<String, SpecStructure.Field> entry : expected.entrySet()) {
            SpecStructure.Field field = entry.getValue();
            if (!field.required()) {
                continue;
            }
            boolean present = mapping.getValue().stream()
                    .anyMatch(tuple -> entry.getKey().equals(scalarText(tuple.getKeyNode())));
            if (!present) {
                String childPath = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
                violations.add(new SpecViolation(
                        childPath,
                        childPath + " 是必填字段，不能缺失",
                        line(mapping),
                        column(mapping)));
            }
        }
    }

    /**
     * 比对一个值节点与字段结构。
     *
     * @param field     字段结构
     * @param node      值节点
     * @param path      字段路径
     */
    private void checkValue(SpecStructure.Field field, Node node, String path) {
        if (node == null) {
            violations.add(new SpecViolation(path, path + " 的取值不能为空", 1, 1));
            return;
        }
        switch (field.kind()) {
            case SCALAR -> checkScalar(field, node, path);
            case MAPPING -> {
                if (!(node instanceof MappingNode mapping)) {
                    violations.add(typeViolation(path, "映射", node));
                    return;
                }
                checkMapping(mapping, field.children(), path);
            }
            case FREE_MAPPING -> {
                if (!(node instanceof MappingNode mapping)) {
                    violations.add(typeViolation(path, "映射", node));
                    return;
                }
                for (NodeTuple tuple : mapping.getValue()) {
                    Node keyNode = tuple.getKeyNode();
                    String key = scalarText(keyNode);
                    if (key == null) {
                        violations.add(new SpecViolation(
                                path,
                                path + " 的键必须是标量字符串",
                                line(keyNode),
                                column(keyNode)));
                        continue;
                    }
                    checkFreeValue(tuple.getValueNode(), path + "." + key);
                }
            }
            case SEQUENCE -> {
                if (!(node instanceof SequenceNode sequence)) {
                    violations.add(typeViolation(path, "序列", node));
                    return;
                }
                List<Node> items = sequence.getValue();
                for (int index = 0; index < items.size(); index++) {
                    checkValue(field.item(), items.get(index), path + "[" + index + "]");
                }
            }
        }
    }

    /**
     * 比对自由映射中的值 —— 键不校验，值的类型由 YAML 自身推断。
     *
     * @param node 值节点
     * @param path 字段路径
     */
    private void checkFreeValue(Node node, String path) {
        if (node == null) {
            violations.add(new SpecViolation(path, path + " 的取值不能为空", 1, 1));
            return;
        }
        if (node instanceof MappingNode mapping) {
            for (NodeTuple tuple : mapping.getValue()) {
                String key = scalarText(tuple.getKeyNode());
                checkFreeValue(tuple.getValueNode(), path + "." + (key == null ? "?" : key));
            }
        } else if (node instanceof SequenceNode sequence) {
            List<Node> items = sequence.getValue();
            for (int index = 0; index < items.size(); index++) {
                checkFreeValue(items.get(index), path + "[" + index + "]");
            }
        }
    }

    /**
     * 比对一个标量节点与其声明的取值类型。
     *
     * @param field 字段结构
     * @param node  标量节点
     * @param path  字段路径
     */
    private void checkScalar(SpecStructure.Field field, Node node, String path) {
        if (!(node instanceof ScalarNode scalar)) {
            violations.add(typeViolation(path, "标量", node));
            return;
        }
        String expectedType = field.valueType();
        if (expectedType == null) {
            return;
        }
        if (!matchesType(scalar.getTag(), expectedType)) {
            violations.add(new SpecViolation(
                    path,
                    path + " 取值类型非法，允许的类型: " + expectedType + "，实际类型: " + typeName(scalar.getTag()),
                    line(node),
                    column(node)));
        }
    }

    /**
     * 判断 YAML 标签是否与声明的取值类型相符。
     *
     * <p><b>关于整数与浮点的宽度</b>：YAML 的标签体系里
     * <b>没有</b>「32 位整数」与「64 位整数」之分 ——
     * {@code Tag.INT} 同时覆盖两者。因此 {@code Long} 字段接受 {@code Tag.INT}，
     * 由取值阶段按声明类型收窄宽度。
     * 同理 {@code Double} 字段接受 {@code Tag.FLOAT} 与 {@code Tag.INT}
     * （{@code 1} 本身是合法的浮点字面量）。
     *
     * @param tag          YAML 标签
     * @param expectedType 声明的取值类型名
     * @return 是否相符
     */
    private static boolean matchesType(org.yaml.snakeyaml.nodes.Tag tag, String expectedType) {
        return switch (expectedType) {
            case "String" -> Tag.STR.equals(tag);
            case "Integer", "Long" -> Tag.INT.equals(tag);
            case "Double" -> Tag.FLOAT.equals(tag) || Tag.INT.equals(tag);
            case "Boolean" -> Tag.BOOL.equals(tag);
            default -> true;
        };
    }

    /**
     * 返回标签的可读类型名 —— 供违规信息使用。
     *
     * @param tag YAML 标签
     * @return 类型名
     */
    private static String typeName(org.yaml.snakeyaml.nodes.Tag tag) {
        if (Tag.STR.equals(tag)) {
            return "String";
        }
        if (Tag.INT.equals(tag)) {
            return "Integer";
        }
        if (Tag.FLOAT.equals(tag)) {
            return "Double";
        }
        if (Tag.BOOL.equals(tag)) {
            return "Boolean";
        }
        if (Tag.NULL.equals(tag)) {
            return "null";
        }
        return tag.getValue();
    }

    /**
     * 构造「类型不符」的违规项。
     *
     * @param path     字段路径
     * @param expected 期望的形状
     * @param node     实际节点
     * @return 违规项
     */
    private static SpecViolation typeViolation(String path, String expected, Node node) {
        return new SpecViolation(
                path,
                path + " 取值类型非法，期望: " + expected,
                line(node),
                column(node));
    }

    /**
     * 取节点的标量文本；非标量时返回 {@code null}。
     *
     * @param node 节点
     * @return 标量文本
     */
    static String scalarText(Node node) {
        if (node instanceof ScalarNode scalar) {
            return scalar.getValue();
        }
        return null;
    }

    /**
     * 取节点的行号（1 起始）。
     *
     * @param node 节点
     * @return 行号
     */
    static Integer line(Node node) {
        if (node == null) {
            return null;
        }
        Mark mark = node.getStartMark();
        return mark == null ? null : mark.getLine() + 1;
    }

    /**
     * 取节点的列号（1 起始）。
     *
     * @param node 节点
     * @return 列号
     */
    static Integer column(Node node) {
        if (node == null) {
            return null;
        }
        Mark mark = node.getStartMark();
        return mark == null ? null : mark.getColumn() + 1;
    }

    /**
     * 把节点树转换为「普通 Java 值」的映射 —— 供结构化装配使用。
     *
     * <p>标量按 YAML 标签推断类型（{@code int} / {@code long} / {@code double} /
     * {@code boolean} / {@code String}），序列转为 {@code List}，
     * 映射转为 {@code LinkedHashMap}（保持书写顺序）。
     *
     * @param node 节点
     * @return 普通 Java 值
     */
    static Object toPlainValue(Node node) {
        if (node instanceof ScalarNode scalar) {
            return scalarValue(scalar);
        }
        if (node instanceof SequenceNode sequence) {
            List<Object> values = new ArrayList<>();
            for (Node item : sequence.getValue()) {
                values.add(toPlainValue(item));
            }
            return List.copyOf(values);
        }
        if (node instanceof MappingNode mapping) {
            Map<String, Object> values = new LinkedHashMap<>();
            for (NodeTuple tuple : mapping.getValue()) {
                String key = scalarText(tuple.getKeyNode());
                if (key == null) {
                    continue;
                }
                values.put(key, toPlainValue(tuple.getValueNode()));
            }
            return values;
        }
        return null;
    }

    /**
     * 取标量的普通 Java 值。
     *
     * @param scalar 标量节点
     * @return 普通 Java 值
     */
    static Object scalarValue(ScalarNode scalar) {
        org.yaml.snakeyaml.nodes.Tag tag = scalar.getTag();
        String text = scalar.getValue();
        if (Tag.INT.equals(tag)) {
            try {
                return Integer.valueOf(text);
            } catch (NumberFormatException exception) {
                return text;
            }
        }
        if (Tag.FLOAT.equals(tag)) {
            try {
                return Double.valueOf(text);
            } catch (NumberFormatException exception) {
                return text;
            }
        }
        if (Tag.BOOL.equals(tag)) {
            return Boolean.valueOf(text);
        }
        if (Tag.NULL.equals(tag)) {
            return null;
        }
        return text;
    }
}