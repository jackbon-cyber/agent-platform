package io.github.itaudio.agentplatform.bi.ontology;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.EntityMapping;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BI 本体加载器 —— 把本体目录读成 {@link BiOntology} 快照。
 *
 * <p><b>严格性是本类的核心</b>：
 * 任何 YAML 字段若不在对应定义的允许集合中，立即抛
 * {@link OntologyLoadException}，消息形如 {@code metrics/sales.yaml:10 - 字段 <name> 不被识别}。
 *
 * <p><b>为什么不静默丢弃未知字段</b>：
 * 作者写 {@code expressione:}（拼错）时，若加载器静默忽略，
 * 结果是「指标没有口径」—— 而校验器会报「指标缺少口径表达式」，
 * 作者跑到指标定义前才发现真正的问题是<b>一个拼写错误</b>。
 * 两层报错指向同一个根因时，作者会困惑；
 * 严格加载让错误在<b>第一现场</b>暴露。
 *
 * <p><b>为什么报错用相对路径</b>：
 * 报错会被写进日志、贴进 issue、转发给同事。
 * 绝对路径带着构建机的用户名与盘符，换台机器看就失去定位价值。
 *
 * <p><b>本体目录结构</b>：
 * <pre>
 * ontology/
 * ├── ontology.yaml       # 入口：id / version / subjectDomain + 三要素清单
 * ├── metrics/            # 指标定义
 * ├── dimensions/         # 维度定义
 * └── entities/           # 实体映射
 * </pre>
 *
 * <p><b>本类无状态</b>：所有路径上下文都作为参数向下传递，
 * 因此同一个加载器实例可被并发使用。
 */
public final class BiOntologyLoader {

    /** 注释型字段 —— 允许存在但不参与建模的自由文本说明。 */
    private static final Set<String> ANNOTATION_KEYS = Set.of("note", "description", "comment");

    /** 指标定义的允许字段。 */
    private static final Set<String> METRIC_KEYS = Set.of(
            "id",
            "name",
            "expression",
            "unit",
            "version",
            "subjectDomain",
            "dimensions",
            "sourceTable",
            "sourceFields",
            "deprecated");

    /** 维度定义的允许字段。 */
    private static final Set<String> DIMENSION_KEYS = Set.of(
            "id",
            "name",
            "subjectDomain",
            "sourceTable",
            "sourceField",
            "values",
            "valueDomainTable",
            "valueDomainField",
            "deprecated");

    /** 实体映射的允许字段。 */
    private static final Set<String> ENTITY_KEYS = Set.of(
            "id",
            "name",
            "subjectDomain",
            "sourceTable",
            "sourceFields",
            "deprecated");

    /** 本体入口文件的允许字段。 */
    private static final Set<String> ROOT_KEYS = Set.of(
            "id", "version", "subjectDomain", "metrics", "dimensions", "entities");

    /**
     * 加载本体目录。
     *
     * @param ontologyDir 本体目录（其下应有 {@code ontology.yaml}）；不可为 {@code null}
     * @return 本体快照
     * @throws OntologyLoadException 目录结构不符、字段不被识别或取值非法时抛出
     */
    public BiOntology load(Path ontologyDir) {
        if (ontologyDir == null) {
            throw new IllegalArgumentException("本体目录不能为空");
        }
        Path dir = ontologyDir.toAbsolutePath().normalize();
        Path descriptor = dir.resolve("ontology.yaml");
        if (!Files.isRegularFile(descriptor)) {
            throw new OntologyLoadException(
                    "ontology.yaml",
                    OntologyLoadException.UNKNOWN_LINE,
                    "本体目录缺少 ontology.yaml");
        }

        YamlNode root = YamlNode.parse(descriptor);
        if (root == null || !root.isMap()) {
            throw new OntologyLoadException("ontology.yaml", 1, "ontology.yaml 必须是映射");
        }
        checkKeys(root, dir, descriptor, ROOT_KEYS);

        String id = requiredString(root, dir, descriptor, "id");
        String version = requiredString(root, dir, descriptor, "version");
        String subjectDomain = requiredString(root, dir, descriptor, "subjectDomain");

        Map<String, MetricDefinition> metrics = new LinkedHashMap<>();
        Map<String, DimensionDefinition> dimensions = new LinkedHashMap<>();
        Map<String, EntityMapping> entities = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        Map<String, Integer> metricLines = new LinkedHashMap<>();
        Map<String, Integer> dimensionLines = new LinkedHashMap<>();
        Map<String, Integer> entityLines = new LinkedHashMap<>();

        loadMetrics(dir, descriptor, root, metrics, sources, metricLines);
        loadDimensions(dir, descriptor, root, dimensions, sources, dimensionLines);
        loadEntities(dir, descriptor, root, entities, sources, entityLines);

        return new BiOntology(
                id,
                version,
                subjectDomain,
                metrics,
                dimensions,
                entities,
                sources,
                metricLines,
                dimensionLines,
                entityLines);
    }

    /**
     * 加载全部指标定义。
     *
     * @param dir         本体根目录
     * @param descriptor  入口文件
     * @param root        入口文件节点
     * @param metrics     指标定义收集容器
     * @param sources     源文件路径收集容器
     * @param lines       行号收集容器
     */
    private void loadMetrics(
            Path dir,
            Path descriptor,
            YamlNode root,
            Map<String, MetricDefinition> metrics,
            Map<String, String> sources,
            Map<String, Integer> lines) {
        for (Path file : resolveFiles(root, dir, descriptor, "metrics", "metrics")) {
            YamlNode tree = YamlNode.parse(file);
            if (tree == null) {
                continue;
            }
            String relative = relativeSource(dir, file);
            for (YamlNode node : listUnder(tree, file, "metrics")) {
                checkKeys(node, dir, file, METRIC_KEYS);
                MetricDefinition definition = readMetric(node, dir, file);
                if (metrics.put(definition.metricId(), definition) != null) {
                    throw new OntologyLoadException(
                            relativeSource(dir, file),
                            node.line(),
                            "指标 id 重复: " + definition.metricId());
                }
                sources.put(definition.metricId(), relative);
                lines.put(definition.metricId(), node.line());
            }
        }
    }

    /**
     * 加载全部维度定义。
     *
     * @param dir        本体根目录
     * @param descriptor 入口文件
     * @param root       入口文件节点
     * @param dimensions 维度定义收集容器
     * @param sources    源文件路径收集容器
     * @param lines      行号收集容器
     */
    private void loadDimensions(
            Path dir,
            Path descriptor,
            YamlNode root,
            Map<String, DimensionDefinition> dimensions,
            Map<String, String> sources,
            Map<String, Integer> lines) {
        for (Path file : resolveFiles(root, dir, descriptor, "dimensions", "dimensions")) {
            YamlNode tree = YamlNode.parse(file);
            if (tree == null) {
                continue;
            }
            String relative = relativeSource(dir, file);
            for (YamlNode node : listUnder(tree, file, "dimensions")) {
                checkKeys(node, dir, file, DIMENSION_KEYS);
                DimensionDefinition definition = readDimension(node, dir, file);
                if (dimensions.put(definition.dimensionId(), definition) != null) {
                    throw new OntologyLoadException(
                            relativeSource(dir, file),
                            node.line(),
                            "维度 id 重复: " + definition.dimensionId());
                }
                sources.put(definition.dimensionId(), relative);
                lines.put(definition.dimensionId(), node.line());
            }
        }
    }

    /**
     * 加载全部实体映射。
     *
     * @param dir        本体根目录
     * @param descriptor 入口文件
     * @param root       入口文件节点
     * @param entities   实体映射收集容器
     * @param sources    源文件路径收集容器
     * @param lines      行号收集容器
     */
    private void loadEntities(
            Path dir,
            Path descriptor,
            YamlNode root,
            Map<String, EntityMapping> entities,
            Map<String, String> sources,
            Map<String, Integer> lines) {
        for (Path file : resolveFiles(root, dir, descriptor, "entities", "entities")) {
            YamlNode tree = YamlNode.parse(file);
            if (tree == null) {
                continue;
            }
            String relative = relativeSource(dir, file);
            for (YamlNode node : listUnder(tree, file, "entities")) {
                checkKeys(node, dir, file, ENTITY_KEYS);
                EntityMapping definition = readEntity(node, dir, file);
                if (entities.put(definition.entityId(), definition) != null) {
                    throw new OntologyLoadException(
                            relativeSource(dir, file),
                            node.line(),
                            "实体 id 重复: " + definition.entityId());
                }
                sources.put(definition.entityId(), relative);
                lines.put(definition.entityId(), node.line());
            }
        }
    }

    /**
     * 读取一个指标定义。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @return 指标定义
     */
    private MetricDefinition readMetric(YamlNode node, Path dir, Path file) {
        String metricId = requiredString(node, dir, file, "id");
        String name = requiredString(node, dir, file, "name");
        // 口径表达式必填 —— 「指标必须绑定口径表达式」是业务完整性规则，
        // 在加载期就拦下，报错信息直接指向那一行。
        String expression = requiredString(node, dir, file, "expression");
        String unit = optionalString(node, dir, file, "unit");
        String version = optionalString(node, dir, file, "version");
        String domain = optionalString(node, dir, file, "subjectDomain");
        List<String> dimensionIds = stringList(node, dir, file, "dimensions");
        String sourceTable = requiredString(node, dir, file, "sourceTable");
        List<String> sourceFields = stringList(node, dir, file, "sourceFields");
        boolean deprecated = readBoolean(node, dir, file, "deprecated");
        return new MetricDefinition(
                metricId,
                name,
                expression,
                unit,
                version == null ? "1.0.0" : version,
                domain == null ? "" : domain,
                dimensionIds,
                sourceTable,
                sourceFields,
                deprecated);
    }

    /**
     * 读取一个维度定义。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @return 维度定义
     */
    private DimensionDefinition readDimension(YamlNode node, Path dir, Path file) {
        String dimensionId = requiredString(node, dir, file, "id");
        String name = requiredString(node, dir, file, "name");
        String domain = requiredString(node, dir, file, "subjectDomain");
        String sourceTable = requiredString(node, dir, file, "sourceTable");
        String sourceField = requiredString(node, dir, file, "sourceField");
        List<String> values = stringList(node, dir, file, "values");
        String valueDomainTable = optionalString(node, dir, file, "valueDomainTable");
        String valueDomainField = optionalString(node, dir, file, "valueDomainField");
        boolean deprecated = readBoolean(node, dir, file, "deprecated");
        return new DimensionDefinition(
                dimensionId,
                name,
                domain,
                sourceTable,
                sourceField,
                values,
                valueDomainTable,
                valueDomainField,
                deprecated);
    }

    /**
     * 读取一个实体映射。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @return 实体映射
     */
    private EntityMapping readEntity(YamlNode node, Path dir, Path file) {
        String entityId = requiredString(node, dir, file, "id");
        String name = requiredString(node, dir, file, "name");
        String domain = requiredString(node, dir, file, "subjectDomain");
        String sourceTable = requiredString(node, dir, file, "sourceTable");
        List<String> sourceFields = stringList(node, dir, file, "sourceFields");
        boolean deprecated = readBoolean(node, dir, file, "deprecated");
        return new EntityMapping(
                entityId,
                name,
                domain,
                sourceTable,
                sourceFields,
                deprecated);
    }

    /**
     * 解析某键下声明的文件清单。
     *
     * <p>键缺省时加载该目录下的全部 YAML；
     * <b>键缺省且目录也不存在时报错</b> ——
     * 静默返回空列表会让「整个 metrics/ 目录缺失」看起来像「本域没有指标」。
     *
     * @param root       入口文件节点
     * @param dir        本体根目录
     * @param descriptor 入口文件
     * @param key        键名
     * @param subDir     子目录名
     * @return 文件清单
     */
    private List<Path> resolveFiles(
            YamlNode root, Path dir, Path descriptor, String key, String subDir) {
        List<Path> files = new ArrayList<>();
        YamlNode list = root.get(key);
        if (list == null) {
            Path folder = dir.resolve(subDir);
            if (!Files.isDirectory(folder)) {
                throw new OntologyLoadException(
                        "ontology.yaml",
                        root.line(),
                        "ontology.yaml 未声明 " + key + "，且目录 " + subDir + "/ 不存在");
            }
            try (var stream = Files.list(folder)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".yaml")
                                || path.getFileName().toString().endsWith(".yml"))
                        .sorted()
                        .forEach(files::add);
            } catch (IOException exception) {
                throw new OntologyLoadException(
                        relativeSource(dir, folder),
                        OntologyLoadException.UNKNOWN_LINE,
                        "目录读取失败: " + exception.getMessage(),
                        exception);
            }
            return files;
        }
        if (!list.isSeq()) {
            throw new OntologyLoadException(
                    "ontology.yaml", root.lineOf(key), key + " 必须是文件名列表");
        }
        for (YamlNode item : list.items()) {
            if (item.kind() != YamlNode.Kind.SCALAR) {
                throw new OntologyLoadException(
                        "ontology.yaml", item.line(), key + " 的元素必须是文件名");
            }
            Path file = resolveInside(dir, subDir + "/" + item.scalar(), descriptor, item.line(), key);
            if (!Files.isRegularFile(file)) {
                throw new OntologyLoadException(
                        relativeSource(dir, file), item.line(), "ontology.yaml 引用的文件不存在");
            }
            files.add(file);
        }
        return files;
    }

    /**
     * 解析本体根目录下的相对路径，并校验不越界。
     *
     * <p>越界（{@code ../} 逃逸或绝对路径）一律拒绝 ——
     * 本体文件不应把加载范围引到本体目录之外。
     *
     * @param root       本体根目录
     * @param relative   相对路径
     * @param descriptor 入口文件
     * @param line       行号
     * @param key        键名
     * @return 解析后的绝对路径
     */
    private Path resolveInside(
            Path root, String relative, Path descriptor, int line, String key) {
        Path resolved = root.resolve(relative).normalize();
        Path normalizedRoot = root.toAbsolutePath().normalize();
        if (!resolved.toAbsolutePath().normalize().startsWith(normalizedRoot)) {
            throw new OntologyLoadException(
                    "ontology.yaml", line, key + " 引用的路径越出本体目录: " + relative);
        }
        return resolved;
    }

    /**
     * 从 YAML 文档中取出条目列表。
     *
     * <p>支持三种形态：顶层就是列表；顶层是含 {@code key} 的映射；顶层是单个带 {@code id} 的映射。
     *
     * <p><b>都不满足时报错</b> ——
     * 静默返回空列表会让「键名拼错」看起来像「该文件没有定义任何条目」。
     *
     * @param tree 文档节点
     * @param file 源文件
     * @param key  列表键名
     * @return 条目列表
     */
    private List<YamlNode> listUnder(YamlNode tree, Path file, String key) {
        if (tree.isSeq()) {
            return tree.items();
        }
        if (!tree.isMap()) {
            throw new OntologyLoadException(tree.fileNameHint(), tree.line(), "期望映射或列表");
        }
        YamlNode list = tree.get(key);
        if (list != null) {
            if (!list.isSeq()) {
                throw new OntologyLoadException(
                        tree.fileNameHint(), tree.lineOf(key), key + " 必须是列表");
            }
            return list.items();
        }
        if (tree.get("id") != null) {
            return List.of(tree);
        }
        throw new OntologyLoadException(
                tree.fileNameHint(),
                tree.line(),
                "顶层既没有列表键 " + key + "，也没有单个带 id 的条目；实际顶层键为 "
                        + tree.keys());
    }

    /**
     * 未知字段检查。
     *
     * @param node    节点
     * @param dir     本体根目录
     * @param file    源文件
     * @param allowed 允许的键集合
     */
    private void checkKeys(YamlNode node, Path dir, Path file, Set<String> allowed) {
        for (YamlNode.Entry entry : node.entries()) {
            if (allowed.contains(entry.key()) || ANNOTATION_KEYS.contains(entry.key())) {
                continue;
            }
            throw new OntologyLoadException(
                    relativeSource(dir, file),
                    entry.keyLine(),
                    "字段 " + entry.key() + " 不被识别");
        }
    }

    /**
     * 读取必填字符串。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @param key  键名
     * @return 字符串值
     */
    private String requiredString(YamlNode node, Path dir, Path file, String key) {
        YamlNode value = node.get(key);
        if (value == null || value.kind() != YamlNode.Kind.SCALAR) {
            throw new OntologyLoadException(
                    relativeSource(dir, file),
                    node.lineOf(key),
                    "缺少必填字段 " + key);
        }
        return value.scalar();
    }

    /**
     * 读取可选字符串。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @param key  键名
     * @return 字符串值；缺失时返回 {@code null}
     */
    private String optionalString(YamlNode node, Path dir, Path file, String key) {
        YamlNode value = node.get(key);
        if (value == null) {
            return null;
        }
        if (value.kind() != YamlNode.Kind.SCALAR) {
            throw new OntologyLoadException(
                    relativeSource(dir, file),
                    node.lineOf(key),
                    "字段 " + key + " 必须是标量");
        }
        return value.scalar();
    }

    /**
     * 读取布尔标记。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @param key  键名
     * @return 布尔值；缺失时为 {@code false}
     */
    private boolean readBoolean(YamlNode node, Path dir, Path file, String key) {
        YamlNode value = node.get(key);
        if (value == null) {
            return false;
        }
        String raw = value.scalar();
        if ("true".equalsIgnoreCase(raw)) {
            return true;
        }
        if ("false".equalsIgnoreCase(raw)) {
            return false;
        }
        throw new OntologyLoadException(
                relativeSource(dir, file),
                node.lineOf(key),
                "字段 " + key + " 必须是布尔值，实际为: " + raw);
    }

    /**
     * 读取字符串列表。
     *
     * @param node 节点
     * @param dir  本体根目录
     * @param file 源文件
     * @param key  键名
     * @return 字符串列表；缺失时返回空列表
     */
    private List<String> stringList(YamlNode node, Path dir, Path file, String key) {
        YamlNode value = node.get(key);
        if (value == null) {
            return List.of();
        }
        if (!value.isSeq()) {
            throw new OntologyLoadException(
                    relativeSource(dir, file),
                    node.lineOf(key),
                    "字段 " + key + " 必须是列表");
        }
        List<String> result = new ArrayList<>();
        for (YamlNode item : value.items()) {
            result.add(item.scalar());
        }
        return result;
    }

    /**
     * 计算定义文件相对本体根目录的路径（POSIX 分隔符）。
     *
     * <p>用相对路径而不是绝对路径 —— 溯源标记必须稳定且与机器无关。
     *
     * @param ontologyRoot 本体根目录
     * @param file         定义文件
     * @return 相对路径
     */
    private String relativeSource(Path ontologyRoot, Path file) {
        Path root = ontologyRoot.toAbsolutePath().normalize();
        Path target = file.toAbsolutePath().normalize();
        if (target.startsWith(root)) {
            return root.relativize(target).toString().replace('\\', '/');
        }
        return target.toString().replace('\\', '/');
    }
}
