package io.github.itaudio.agentplatform.spec.yaml;

import java.util.List;
import java.util.Map;

/**
 * YAML 定义的字段结构 —— 声明式描述 {@code AgentSpec} 的形状。
 *
 * <p><b>为什么用「结构」而不是「直接反序列化」</b>：
 * 普通的反序列化只能报「未知字段」，**报不出字段的位置**；
 * 而规格要求「未知字段 SHALL 被拒绝并指出字段名与所在位置」。
 * 因此本模块先按结构逐节点比对 YAML 树，比对时<b>手里握着节点的位置标记</b>，
 * 于是每一个未知字段、每一个类型错误都能给出精确的行号与列号。
 *
 * <p><b>结构与 {@code AgentSpec} 同源</b>：本结构是 {@code AgentSpec}
 * 各 record 的字段投影。结构新增字段时，必须同步 {@code AgentSpec}
 * （由 {@code AgentSpecParserTest} 的「结构与 record 字段一一对应」守护拦截）。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
final class SpecStructure {

    /** 字段种类。 */
    enum Kind {
        /** 标量（字符串 / 数字 / 布尔）。 */
        SCALAR,
        /** 映射（键 → 值）。 */
        MAPPING,
        /** 序列（有序列表）。 */
        SEQUENCE,
        /** 自由映射 —— 键与值都不受约束（如能力的 {@code config}）。 */
        FREE_MAPPING
    }

    /**
     * 单个字段的结构。
     *
     * @param name       字段名
     * @param kind       字段种类
     * @param children   子字段（仅 {@link Kind#MAPPING} 且非自由映射时有）
     * @param item       序列元素的结构（仅 {@link Kind#SEQUENCE} 时有）
     * @param required   是否必填
     * @param valueType  标量的取值类型名（{@code String} / {@code Integer} / {@code Long}
     *                   / {@code Double} / {@code Boolean}）；自由标量时为 {@code null}
     */
    record Field(
            String name,
            Kind kind,
            Map<String, Field> children,
            Field item,
            boolean required,
            String valueType) {

        /**
         * 构造标量字段。
         *
         * @param name      字段名
         * @param required  是否必填
         * @param valueType 取值类型名
         * @return 字段结构
         */
        static Field scalar(String name, boolean required, String valueType) {
            return new Field(name, Kind.SCALAR, Map.of(), null, required, valueType);
        }

        /**
         * 构造对象型字段（子字段受约束）。
         *
         * @param name     字段名
         * @param required 是否必填
         * @param children 子字段
         * @return 字段结构
         */
        static Field object(String name, boolean required, Field... children) {
            Map<String, Field> map = new java.util.LinkedHashMap<>();
            for (Field child : children) {
                map.put(child.name(), child);
            }
            return new Field(name, Kind.MAPPING, Map.copyOf(map), null, required, null);
        }

        /**
         * 构造自由映射字段 —— 键与值都不受约束。
         *
         * <p>用于能力的 {@code config} 与工具的 {@code config}：
         * 它们的键集合由 {@link io.github.itaudio.agentplatform.spec.CapabilityConfigSchema}
         * 逐能力约束，**不在 YAML 结构层重复**（避免两份来源漂移）。
         *
         * @param name     字段名
         * @param required 是否必填
         * @return 字段结构
         */
        static Field freeMapping(String name, boolean required) {
            return new Field(name, Kind.FREE_MAPPING, Map.of(), null, required, null);
        }

        /**
         * 构造序列字段。
         *
         * @param name     字段名
         * @param required 是否必填
         * @param item     元素结构
         * @return 字段结构
         */
        static Field sequence(String name, boolean required, Field item) {
            return new Field(name, Kind.SEQUENCE, Map.of(), item, required, null);
        }

        /**
         * 构造对象型数组字段（元素是对象）。
         *
         * @param name     字段名
         * @param required 是否必填
         * @param children 元素对象的子字段
         * @return 字段结构
         */
        static Field objectSequence(String name, boolean required, Field... children) {
            Field item = object(name + "[]", false, children);
            return sequence(name, required, item);
        }
    }

    /** 智能体定义根结构。 */
    static final Field ROOT = Field.object(
            "",
            true,
            Field.scalar("apiVersion", false, "String"),
            Field.scalar("kind", false, "String"),
            Field.object(
                    "metadata",
                    true,
                    Field.scalar("name", true, "String"),
                    Field.scalar("version", true, "String"),
                    Field.scalar("description", false, "String"),
                    Field.scalar("owner", false, "String")),
            Field.object(
                    "model",
                    true,
                    Field.scalar("provider", true, "String"),
                    Field.scalar("model", true, "String"),
                    Field.freeMapping("parameters", false),
                    Field.scalar("fallbackModel", false, "String"),
                    Field.freeMapping("samplingParams", false),
                    Field.scalar("maxIterations", false, "Integer"),
                    Field.scalar("executionTimeout", false, "Long")),
            Field.scalar("sysPrompt", false, "String"),
            Field.objectSequence(
                    "capabilities",
                    false,
                    Field.scalar("id", true, "String"),
                    Field.freeMapping("config", false)),
            Field.objectSequence(
                    "tools",
                    false,
                    Field.scalar("id", true, "String"),
                    Field.scalar("permissionPolicy", false, "String"),
                    Field.freeMapping("config", false)),
            Field.objectSequence(
                    "integrations",
                    false,
                    Field.scalar("id", true, "String"),
                    Field.scalar("type", true, "String"),
                    Field.scalar("endpoint", false, "String"),
                    Field.scalar("enabled", false, "Boolean"),
                    Field.freeMapping("config", false),
                    // 端口选择段 —— 可选。
                    //
                    // 必须在此登记：形状层对未声明字段一律拒绝，
                    // 不登记的话 YAML 里写 ports 会被当成未知字段直接拒掉，
                    // 新段就成了「声明了但用不了」。
                    //
                    // options 用自由映射：它是实现方的差异化配置，
                    // 键集合由各实现自己定义，不在形状层约束。
                    Field.objectSequence(
                            "ports",
                            false,
                            Field.scalar("portId", true, "String"),
                            Field.scalar("implementationId", true, "String"),
                            Field.freeMapping("options", false))),
            Field.objectSequence(
                    "subAgents",
                    false,
                    Field.scalar("name", true, "String"),
                    // 形状层可选、语义层强制非空 ——
                    // 语义层的 SpecValidator 报错更早且带字段路径，精度更高，
                    // 故此处保持「可选」，不在形状层重复强制。
                    Field.scalar("description", false, "String"),
                    Field.scalar("ref", true, "String"),
                    Field.sequence("capabilities", false, Field.scalar("", false, "String")),
                    // 权限组字段 —— 全部可选，缺省取安全值
                    // （无额外工具、不可见、迭代上限交由框架决定）。
                    Field.sequence("tools", false, Field.scalar("", false, "String")),
                    Field.scalar("exposeToUser", false, "Boolean"),
                    Field.scalar("maxIters", false, "Integer")),
            Field.object(
                    "sessionPolicy",
                    false,
                    Field.scalar("timeout", false, "Long"),
                    Field.scalar("maxTurns", false, "Integer"),
                    Field.scalar("historyWindow", false, "Integer"),
                    Field.scalar("persistent", false, "Boolean")),
            // 工作区与上下文压缩策略 —— 可选段落。
            // 存在是为了让既有 Markdown + YAML 前置元数据格式转换过来时
            // 「工作区模式」与「上下文压缩策略」能被保留（互操作要求语义等价）。
            Field.object(
                    "workspace",
                    false,
                    Field.scalar("mode", false, "String"),
                    Field.scalar("path", false, "String")),
            Field.object(
                    "compaction",
                    false,
                    Field.scalar("triggerMessages", false, "Integer"),
                    Field.scalar("keepMessages", false, "Integer"),
                    Field.scalar("triggerTokens", false, "Integer"),
                    Field.scalar("keepRecentUserMessages", false, "Integer")));

    private SpecStructure() {
    }

    /**
     * 返回根字段的子字段集合（按声明顺序）。
     *
     * @return 子字段列表
     */
    static List<Field> rootChildren() {
        return List.copyOf(ROOT.children().values());
    }
}