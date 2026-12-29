package io.github.itaudio.agentplatform.spec.yaml;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.CompactionSpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.SpecValidationException;
import io.github.itaudio.agentplatform.spec.SpecValidator;
import io.github.itaudio.agentplatform.spec.SpecViolation;
import io.github.itaudio.agentplatform.spec.SubAgentSpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import io.github.itaudio.agentplatform.spec.WorkspaceSpec;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;

/**
 * AgentSpec 的 YAML 解析器 —— 严格字段校验，未知字段报错并定位到行列。
 *
 * <p><b>契约层与序列化库无关</b>：本类的<b>公开签名</b>只出现
 * {@link AgentSpec} / {@link SpecViolation} 等平台类型，
 * **不出现任何 YAML 库的类** —— 换 YAML 实现不影响调用方。
 * YAML 库只出现在<b>方法体</b>里，属实现细节。
 *
 * <p><b>与既有校验器的协同</b>：
 * <ul>
 *   <li><b>本类</b>负责「形状」：字段是否已知、必填字段是否存在、类型是否匹配。
 *       未知字段在此被拒绝，并给出<b>字段名 + 行号 + 列号</b>。</li>
 *   <li><b>{@link SpecValidator}</b>负责「语义」：枚举取值、数值范围、
 *       能力标识可识别性、逐工具策略值域等。
 *       解析完成后本类<b>调用同一个 {@code SpecValidator}</b>，
 *       因此 YAML 与 JSON 两条入口的语义规则<b>完全一致</b> ——
 *       不存在「YAML 放行、JSON 拒绝」的规则漂移。</li>
 * </ul>
 *
 * <p><b>失败路径无残留</b>：解析失败时抛出的 {@link SpecParseException}
 * 携带<b>完整</b>的违规列表；本类<b>不返回</b>任何部分构造的
 * {@code AgentSpec}。调用方拿到的要么是完整的定义，要么是一个异常。
 *
 * <p><b>零技术栈类型外泄</b>：YAML 库（SnakeYAML）只在本模块内部使用，
 * 不出现在任何公开签名与返回类型中。
 */
public final class AgentSpecParser {

    /** 解析用的 YAML 读取器配置 —— 禁止重复键（重复键是定义错误，不是覆盖）。 */
    private static LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(50);
        return options;
    }

    /**
     * 解析 YAML 文本为智能体定义。
     *
     * @param yaml YAML 文本
     * @return 智能体定义
     * @throws SpecParseException YAML 非法、字段未知、必填缺失或语义校验未通过时抛出
     */
    public static AgentSpec parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new SpecParseException(
                    "YAML 内容为空",
                    List.of(new SpecViolation("", "YAML 内容不能为空", 1, 1)));
        }

        Node root;
        try {
            Yaml reader = new Yaml(loaderOptions());
            root = reader.compose(new StringReader(yaml));
        } catch (MarkedYAMLException exception) {
            throw new SpecParseException(
                    "YAML 语法错误: " + exception.getProblem(),
                    List.of(markedViolation(exception)));
        } catch (RuntimeException exception) {
            throw new SpecParseException(
                    "YAML 解析失败: " + exception.getMessage(),
                    List.of(new SpecViolation("", "YAML 解析失败: " + exception.getMessage(), 1, 1)));
        }

        // ① 形状层：未知字段 / 必填缺失 / 类型不符 —— 带行列位置。
        StrictNodeChecker checker = new StrictNodeChecker();
        List<SpecViolation> violations = new ArrayList<>(checker.check(root));

        // ② 语义层：复用 SpecValidator —— 与 JSON 入口同一套规则。
        AgentSpec spec = null;
        if (violations.isEmpty()) {
            spec = toAgentSpec(root);
            List<SpecViolation> semantic = new SpecValidator().validate(spec);
            for (SpecViolation violation : semantic) {
                violations.add(withLocation(violation, root));
            }
        }

        if (!violations.isEmpty()) {
            throw new SpecParseException(
                    "智能体定义校验失败，共 " + violations.size() + " 项违规", List.copyOf(violations));
        }
        return spec;
    }

    /**
     * 解析 YAML 文本，返回全部违规项而非抛异常。
     *
     * <p>供需要「收集全部问题」而非「遇到第一个问题就停」的场景使用
     * （如 Maven 插件的 {@code agent:validate} goal）。
     *
     * @param yaml YAML 文本
     * @return 违规项列表；合法时返回空列表
     */
    public static List<SpecViolation> parseStrict(String yaml) {
        try {
            parse(yaml);
            return List.of();
        } catch (SpecParseException exception) {
            return exception.violations();
        }
    }

    /**
     * 把语法错误转为带位置的违规项。
     *
     * @param exception 带标记的 YAML 异常
     * @return 违规项
     */
    private static SpecViolation markedViolation(MarkedYAMLException exception) {
        Integer line = null;
        Integer column = null;
        if (exception.getProblemMark() != null) {
            line = exception.getProblemMark().getLine() + 1;
            column = exception.getProblemMark().getColumn() + 1;
        }
        String message = exception.getProblem() == null
                ? exception.getMessage()
                : exception.getProblem();
        return new SpecViolation("", "YAML 语法错误: " + message, line, column);
    }

    /**
     * 给语义违规补上位置信息。
     *
     * <p>语义违规来自 {@link SpecValidator}，它不认识 YAML 的位置标记。
     * 这里按<b>字段路径</b>回查 YAML 树，找到对应节点的位置 ——
     * 于是「枚举取值非法」这类语义错误同样能定位到行列。
     *
     * @param violation 语义违规
     * @param root      YAML 根节点
     * @return 带位置的违规项
     */
    private static SpecViolation withLocation(SpecViolation violation, Node root) {
        if (violation.line() != null) {
            return violation;
        }
        Node located = locate(root, violation.field());
        if (located == null) {
            return violation;
        }
        return new SpecViolation(
                violation.field(),
                violation.message(),
                StrictNodeChecker.line(located),
                StrictNodeChecker.column(located));
    }

    /**
     * 按字段路径在 YAML 树中定位节点。
     *
     * <p>支持的路径形态：
     * {@code metadata.name}、{@code capabilities[0].config.topK}。
     *
     * @param root  根节点
     * @param path  字段路径
     * @return 命中的节点；未命中时返回 {@code null}
     */
    private static Node locate(Node root, String path) {
        if (path == null || path.isBlank()) {
            return root;
        }
        Node current = root;
        for (String segment : path.split("\\.")) {
            String name = segment;
            int bracket = segment.indexOf('[');
            if (bracket >= 0) {
                name = segment.substring(0, bracket);
            }
            if (!name.isEmpty()) {
                current = child(current, name);
                if (current == null) {
                    return null;
                }
            }
            if (bracket < 0) {
                continue;
            }
            int close = segment.lastIndexOf(']');
            if (close <= bracket) {
                return current;
            }
            String indexText = segment.substring(bracket + 1, close);
            try {
                int index = Integer.parseInt(indexText);
                if (!(current instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
                    return null;
                }
                List<Node> items = sequence.getValue();
                if (index < 0 || index >= items.size()) {
                    return null;
                }
                current = items.get(index);
            } catch (NumberFormatException exception) {
                return current;
            }
        }
        return current;
    }

    /**
     * 取映射节点中某个键对应的值节点。
     *
     * @param node 节点
     * @param key  键名
     * @return 值节点；不存在时返回 {@code null}
     */
    private static Node child(Node node, String key) {
        if (!(node instanceof MappingNode mapping)) {
            return null;
        }
        for (NodeTuple tuple : mapping.getValue()) {
            if (key.equals(StrictNodeChecker.scalarText(tuple.getKeyNode()))) {
                return tuple.getValueNode();
            }
        }
        return null;
    }

    // ---- 节点树 → AgentSpec ------------------------------------------------------------

    /**
     * 把 YAML 节点树转换为智能体定义。
     *
     * @param root 根节点
     * @return 智能体定义
     */
    private static AgentSpec toAgentSpec(Node root) {
        return new AgentSpec(
                text(root, "apiVersion"),
                text(root, "kind"),
                metadata(root),
                model(root),
                text(root, "sysPrompt"),
                capabilities(root),
                tools(root),
                integrations(root),
                subAgents(root),
                sessionPolicy(root),
                workspace(root),
                compaction(root));
    }

    /**
     * 读取工作区声明。
     *
     * @param root 根节点
     * @return 工作区声明；未声明时返回 {@code null}
     */
    private static WorkspaceSpec workspace(Node root) {
        Node node = child(root, "workspace");
        if (node == null) {
            return null;
        }
        return new WorkspaceSpec(text(node, "mode"), text(node, "path"));
    }

    /**
     * 读取上下文压缩策略。
     *
     * @param root 根节点
     * @return 上下文压缩策略；未声明时返回 {@code null}
     */
    private static CompactionSpec compaction(Node root) {
        Node node = child(root, "compaction");
        if (node == null) {
            return null;
        }
        return new CompactionSpec(
                integer(node, "triggerMessages"),
                integer(node, "keepMessages"),
                integer(node, "triggerTokens"),
                integer(node, "keepRecentUserMessages"));
    }

    /**
     * 读取身份元数据。
     *
     * @param root 根节点
     * @return 身份元数据
     */
    private static Metadata metadata(Node root) {
        Node node = child(root, "metadata");
        if (node == null) {
            return null;
        }
        return new Metadata(
                text(node, "name"),
                text(node, "version"),
                text(node, "description"),
                text(node, "owner"));
    }

    /**
     * 读取模型配置。
     *
     * @param root 根节点
     * @return 模型配置
     */
    private static ModelSpec model(Node root) {
        Node node = child(root, "model");
        if (node == null) {
            return null;
        }
        return new ModelSpec(
                text(node, "provider"),
                text(node, "model"),
                freeMap(node, "parameters"),
                text(node, "fallbackModel"),
                freeMap(node, "samplingParams"),
                integer(node, "maxIterations"),
                longValue(node, "executionTimeout"));
    }

    /**
     * 读取能力声明。
     *
     * @param root 根节点
     * @return 能力声明列表
     */
    private static List<CapabilitySpec> capabilities(Node root) {
        Node node = child(root, "capabilities");
        if (!(node instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
            return List.of();
        }
        List<CapabilitySpec> specs = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            specs.add(new CapabilitySpec(text(item, "id"), freeMap(item, "config")));
        }
        return List.copyOf(specs);
    }

    /**
     * 读取工具声明。
     *
     * @param root 根节点
     * @return 工具声明列表
     */
    private static List<ToolSpec> tools(Node root) {
        Node node = child(root, "tools");
        if (!(node instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
            return List.of();
        }
        List<ToolSpec> specs = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            specs.add(new ToolSpec(text(item, "id"), text(item, "permissionPolicy"), freeMap(item, "config")));
        }
        return List.copyOf(specs);
    }

    /**
     * 读取集成声明。
     *
     * @param root 根节点
     * @return 集成声明列表
     */
    private static List<IntegrationSpec> integrations(Node root) {
        Node node = child(root, "integrations");
        if (!(node instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
            return List.of();
        }
        List<IntegrationSpec> specs = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            Boolean enabled = booleanValue(item, "enabled");
            specs.add(new IntegrationSpec(
                    text(item, "id"),
                    text(item, "type"),
                    text(item, "endpoint"),
                    enabled,
                    freeMap(item, "config"),
                    portSelections(item)));
        }
        return List.copyOf(specs);
    }

    /**
     * 读取集成声明里的端口选择段。
     *
     * <p><b>缺省为空列表</b>：既有定义不含该段是<b>完全合法</b>的 ——
     * 未声明端口选择表示「按端口注册表的默认优先级链解析」，
     * 不是错误。因此这里只读不判，形状层的必填校验已在更早一步完成。
     *
     * @param node 集成声明节点
     * @return 端口选择列表；未声明该段时返回空列表
     */
    private static List<PortSelection> portSelections(Node node) {
        Node portsNode = child(node, "ports");
        if (!(portsNode instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
            return List.of();
        }
        List<PortSelection> selections = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            String portId = text(item, "portId");
            String implementationId = text(item, "implementationId");
            Map<String, Object> options = freeMap(item, "options");
            // 端口标识与实现标识是必填项 —— 形状层已校验过，
            // 此处仍做空值兜底，避免构造出非法的选择声明把语义校验的报错盖掉。
            if (portId == null || portId.isBlank() || implementationId == null || implementationId.isBlank()) {
                continue;
            }
            selections.add(new PortSelection(portId, implementationId, options));
        }
        return List.copyOf(selections);
    }

    /**
     * 读取子智能体声明。
     *
     * @param root 根节点
     * @return 子智能体声明列表
     */
    private static List<SubAgentSpec> subAgents(Node root) {
        Node node = child(root, "subAgents");
        if (!(node instanceof org.yaml.snakeyaml.nodes.SequenceNode sequence)) {
            return List.of();
        }
        List<SubAgentSpec> specs = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            specs.add(new SubAgentSpec(
                    text(item, "name"),
                    text(item, "description"),
                    text(item, "ref"),
                    stringList(item, "capabilities"),
                    stringList(item, "tools"),
                    booleanValue(item, "exposeToUser"),
                    integer(item, "maxIters")));
        }
        return List.copyOf(specs);
    }

    /**
     * 读取会话策略。
     *
     * @param root 根节点
     * @return 会话策略
     */
    private static SessionPolicy sessionPolicy(Node root) {
        Node node = child(root, "sessionPolicy");
        if (node == null) {
            return SessionPolicy.defaults();
        }
        return new SessionPolicy(
                longValue(node, "timeout"),
                integer(node, "maxTurns"),
                integer(node, "historyWindow"),
                booleanValue(node, "persistent"));
    }

    /**
     * 读取字符串字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 字符串值；缺失或非标量时返回 {@code null}
     */
    private static String text(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return null;
        }
        Object value = StrictNodeChecker.toPlainValue(child);
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 读取整数字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 整数值；缺失或不可转换时返回 {@code null}
     */
    private static Integer integer(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return null;
        }
        Object value = StrictNodeChecker.toPlainValue(child);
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
     * 读取长整型字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 长整型值；缺失或不可转换时返回 {@code null}
     */
    private static Long longValue(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return null;
        }
        Object value = StrictNodeChecker.toPlainValue(child);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /**
     * 读取布尔字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 布尔值；缺失或不可转换时返回 {@code null}
     */
    private static Boolean booleanValue(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return null;
        }
        Object value = StrictNodeChecker.toPlainValue(child);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value == null) {
            return null;
        }
        return Boolean.valueOf(String.valueOf(value));
    }

    /**
     * 读取自由映射字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 映射；缺失时返回空映射
     */
    private static Map<String, Object> freeMap(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return Map.of();
        }
        Object value = StrictNodeChecker.toPlainValue(child);
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((mapKey, mapValue) -> result.put(String.valueOf(mapKey), mapValue));
            return Map.copyOf(result);
        }
        return Map.of();
    }

    /**
     * 读取字符串列表字段。
     *
     * @param node 父节点
     * @param key  键名
     * @return 字符串列表；缺失时返回空列表
     */
    private static List<String> stringList(Node node, String key) {
        Node child = child(node, key);
        if (child == null) {
            return List.of();
        }
        Object value = StrictNodeChecker.toPlainValue(child);
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                result.add(item == null ? null : String.valueOf(item));
            }
            return List.copyOf(result);
        }
        return List.of();
    }

    /**
     * 保留异常类中 {@link SpecValidationException} 的可达性 ——
     * 解析器的语义校验与该异常共享同一套规则。
     *
     * @return 永远返回 {@code null}；本方法仅为 javadoc 交叉引用而存在
     */
    static Class<?> validationExceptionType() {
        return SpecValidationException.class;
    }
}