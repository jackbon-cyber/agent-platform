package io.github.itaudio.agentplatform.distribution.layer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 分层依赖守护 —— 按 L0-L4 规则校验模块间的依赖方向。
 *
 * <p><b>为什么要有这道守护</b>：
 * 17 层架构里，「依赖只能向内」是全部约束里最容易被破坏的一条 ——
 * 一次「先在 core 里 import 一下 server 的东西，反正能编过」的便利，
 * 就会让分层退化成包名约定。
 * 而 Maven Enforcer 的 {@code bannedDependencies} 只能表达
 * 「某坐标在本模块里不许出现」这类<b>点</b>式禁令，
 * 表达不了「本模块只能依赖 L0-L2 的模块」这类<b>面</b>式约束。
 *
 * <p><b>为什么不能只靠 Enforcer</b>：
 * Enforcer 的 {@code includes}（豁免清单）能表达「只允许某些坐标」，
 * 但要求每个模块把「允许清单」重复写一遍 ——
 * 新增一个模块时，那份清单会被忘记。
 * 而分层规则的<b>权威定义</b>应该只有一处。
 * 本类把「层 → 模块归属」与「层 → 允许依赖的层」集中定义一次，
 * 任何模块的依赖关系都能用它核对。
 *
 * <p><b>为什么用「等级只允许向下」而不是逐对枚举</b>：
 * 逐对枚举（L2 只能依赖 L0/L1/L2……）在层数增加时规则会爆炸，
 * 且新增一层时要改 N 处。等级制只需维护「每层归属哪个等级」，
 * 新增一层只改一处。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它不认识任何构建工具，
 * 只认识「模块名 → 依赖模块名」这张图。
 */
public final class LayerDependencyGuard {

    /** 依赖等级 L0 —— 契约层，无框架依赖。 */
    public static final int LEVEL_CONTRACT = 0;

    /** 依赖等级 L1 —— 装配核心层。 */
    public static final int LEVEL_CORE = 1;

    /** 依赖等级 L2 —— 适配层，唯一允许直接引用厂商 SDK 的层。 */
    public static final int LEVEL_ADAPTER = 2;

    /** 依赖等级 L3 —— 运行与接入层。 */
    public static final int LEVEL_RUNTIME = 3;

    /** 依赖等级 L4 —— 业务应用层。 */
    public static final int LEVEL_APPLICATION = 4;

    /** 等级编号 → 等级名称。 */
    private static final Map<Integer, String> LEVEL_NAMES = Map.of(
            LEVEL_CONTRACT, "L0 契约层",
            LEVEL_CORE, "L1 装配核心层",
            LEVEL_ADAPTER, "L2 适配层",
            LEVEL_RUNTIME, "L3 运行接入层",
            LEVEL_APPLICATION, "L4 业务应用层");

    /**
     * 等级编号 → 该等级<b>允许依赖</b>的等级集合。
     *
     * <p><b>为什么用「允许清单」而不是「等级只允许向下」</b>：
     * 文档 §A.2 的分层规则<b>不是</b>一个单调的等级序列 ——
     * 它对每一级分别规定了「允许依赖哪些」：
     * <ul>
     *   <li>L0 契约层：无框架依赖，也不得依赖任何实现层模块；</li>
     *   <li>L1 装配核心层：允许依赖 L0 <b>与 L2</b> ——
     *       core 需要框架实现的出口（adapter），这是设计而非例外；</li>
     *   <li>L2 适配层：允许依赖 L0（唯一允许直接引用厂商 SDK 的层）；</li>
     *   <li>L3 运行接入层：允许依赖 L1 + L2 + 业务层；</li>
     *   <li>L4 业务应用层：允许依赖 L3。</li>
     * </ul>
     * 若按「等级只能向下」实现，L1→L2 这条<b>合法且必要</b>的依赖会被误判为越层。
     * 因此这里忠实按 §A.2 的表逐级声明允许集合。
     *
     * <p><b>为什么 L0 允许依赖同层的 spec</b>：
     * §A.2 的「L0 无框架依赖」约束的是<b>框架与厂商 SDK</b>，
     * 不是「契约层之间不能互相依赖」。
     * {@code spi} 依赖 {@code spec}（定义模型）是契约层内部的自然关系 ——
     * 两者都在最内圈，都不含任何框架类型。
     * 把它当作越层依赖，会逼着代码把定义模型复制一份到 spi 里 ——
     * 那才是真正破坏分层的做法。
     *
     * <p><b>为什么每一级都允许依赖同层</b>：
     * 同一层内的模块是<b>并列</b>关系，不是上下级 ——
     * {@code server} 依赖 {@code runtime}、{@code starter} 依赖 {@code runtime}、
     * {@code e2e} 依赖 {@code archetype}，都属于同层并列模块之间的正常引用。
     * 把同层依赖判成越层，会逼着开发者为了绕过规则去拆模块或挪层级 ——
     * 那是在惩罚正确的设计。
     * 同层内部的<b>环</b>由另一条规则（环检测）负责拦。
     *
     * <p><b>为什么允许清单放在这里而不是各模块 pom 里</b>：
     * 放各 pom 里的话，每新增一个模块就要复制一遍清单 ——
     * 忘复制的那一个就成了规则的缺口。
     */
    private static final Map<Integer, Set<Integer>> ALLOWED_TARGET_LEVELS = Map.of(
            LEVEL_CONTRACT, Set.of(LEVEL_CONTRACT),
            LEVEL_CORE, Set.of(LEVEL_CONTRACT, LEVEL_CORE, LEVEL_ADAPTER),
            LEVEL_ADAPTER, Set.of(LEVEL_CONTRACT, LEVEL_CORE, LEVEL_ADAPTER),
            LEVEL_RUNTIME,
            Set.of(LEVEL_CONTRACT, LEVEL_CORE, LEVEL_ADAPTER, LEVEL_RUNTIME, LEVEL_APPLICATION),
            LEVEL_APPLICATION,
            Set.of(LEVEL_CONTRACT, LEVEL_CORE, LEVEL_ADAPTER, LEVEL_RUNTIME, LEVEL_APPLICATION));

    /**
     * 模块名 → 依赖等级。
     *
     * <p><b>键一律用不带 {@code agent-platform-} 前缀的短名</b>：
     * 前缀是打包坐标的一部分，不是模块身份 ——
     * 短名才是「 spi 是契约层」这件事的稳定标识。
     *
     * <p><b>为什么这张表是「权威定义」而不是散落在各 pom 里</b>：
     * 依赖规则若分散在各模块的 pom 中，新增模块时「我属于哪一层」
     * 就成了需要重新想一遍的事 —— 而想错的后果是整个工程的分层约束失效。
     * 集中一处，改一处就够。
     */
    private static final Map<String, Integer> MODULE_LEVELS = new LinkedHashMap<>();

    static {
        // L0 契约层 —— 只允许被依赖，不允许依赖任何平台模块。
        MODULE_LEVELS.put("spi", LEVEL_CONTRACT);
        MODULE_LEVELS.put("spec", LEVEL_CONTRACT);
        // L1 装配核心层 —— 依赖 L0 + L2（框架实现出口）。
        MODULE_LEVELS.put("core", LEVEL_CORE);
        // L2 适配层 —— 依赖 L0；唯一允许直接引用厂商 SDK 的层。
        MODULE_LEVELS.put("adapter", LEVEL_ADAPTER);
        // L3 运行接入层。
        MODULE_LEVELS.put("runtime", LEVEL_RUNTIME);
        MODULE_LEVELS.put("server", LEVEL_RUNTIME);
        MODULE_LEVELS.put("starter", LEVEL_RUNTIME);
        MODULE_LEVELS.put("config", LEVEL_RUNTIME);
        // 闭环层 —— 依赖 L1（core）；四条 Loop 的平台级装配。
        // 归入 L3（运行接入层）而非 L1：它虽无 Web 运行时，
        // 但它是<b>部署级装配</b>的产物，语义上与 starter 同侧。
        MODULE_LEVELS.put("loop", LEVEL_RUNTIME);
        // L4 业务应用层。
        MODULE_LEVELS.put("bi", LEVEL_APPLICATION);
        MODULE_LEVELS.put("e2e", LEVEL_APPLICATION);
        // 闭环验证用被测应用 —— L4 业务应用层。
        // 它<b>不依赖任何平台模块</b>：闭环把它当外部被测系统对待，
        // 而不是一个平台内部的组件 —— 平台不认识它。
        MODULE_LEVELS.put("loop-demo", LEVEL_APPLICATION);
        // 构建与打包设施 —— 不参与层级方向判定（它依赖一切，不是被依赖方）。
        MODULE_LEVELS.put("bom", LEVEL_APPLICATION);
        MODULE_LEVELS.put("archetype", LEVEL_APPLICATION);
        MODULE_LEVELS.put("maven-plugin", LEVEL_APPLICATION);
        MODULE_LEVELS.put("distribution", LEVEL_APPLICATION);
    }

    /**
     * 等级编号 → 等级名称。
     *
     * @param level 等级编号
     * @return 等级名称；未知等级返回兜底文案
     */
    public static String levelName(int level) {
        return LEVEL_NAMES.getOrDefault(level, "未知等级 L" + level);
    }

    /**
     * 取模块的依赖等级。
     *
     * @param moduleName 模块名（不含 {@code agent-platform-} 前缀）
     * @return 等级编号
     * @throws IllegalArgumentException 模块未登记时抛出
     */
    public static int levelOf(String moduleName) {
        Integer level = MODULE_LEVELS.get(normalize(moduleName));
        if (level == null) {
            throw new IllegalArgumentException(
                    "模块未登记依赖等级: " + moduleName + "（请在 LayerDependencyGuard 中登记）");
        }
        return level;
    }

    /**
     * 判断某模块是否已登记。
     *
     * @param moduleName 模块名
     * @return 已登记时为 {@code true}
     */
    public static boolean isRegistered(String moduleName) {
        return MODULE_LEVELS.containsKey(normalize(moduleName));
    }

    /**
     * 取全部已登记的模块及其等级。
     *
     * @return 模块名 → 等级编号的映射
     */
    public static Map<String, Integer> moduleLevels() {
        return Map.copyOf(MODULE_LEVELS);
    }

    /**
     * 校验一组依赖关系，返回违规项。
     *
     * <p><b>为什么返回违规清单而不是直接抛异常</b>：
     * 校验结果要能一次性报出<b>全部</b>违规 ——
     * 逐条报错会让开发者改一条跑一次构建，改十几轮。
     *
     * <p><b>校验规则</b>：
     * <ol>
     *   <li>模块必须已登记等级（未登记 = 分层规则没覆盖它，是隐患）；</li>
     *   <li>依赖只能指向<b>等级不大于</b>自己的模块 ——
     *       即「向内依赖」，不得反向依赖更低层；</li>
     *   <li>不得形成环（环意味着依赖方向在某处反转了）。</li>
     * </ol>
     *
     * @param dependencies 模块名 → 它直接依赖的模块名清单
     * @return 违规项清单；全部合规时返回空列表
     */
    public static List<String> validate(Map<String, List<String>> dependencies) {
        List<String> violations = new ArrayList<>();
        if (dependencies == null) {
            return violations;
        }
        for (Map.Entry<String, List<String>> entry : dependencies.entrySet()) {
            String module = normalize(entry.getKey());
            if (!isRegistered(module)) {
                violations.add("模块未登记依赖等级: " + module + "（分层规则未覆盖它）");
                continue;
            }
            int moduleLevel = levelOf(module);
            List<String> targets = entry.getValue() == null ? List.of() : entry.getValue();
            for (String rawTarget : targets) {
                String target = normalize(rawTarget);
                if (!isRegistered(target)) {
                    violations.add(module + " 依赖了未登记等级的模块: " + target);
                    continue;
                }
                int targetLevel = levelOf(target);
                if (!isAllowedTarget(moduleLevel, targetLevel)) {
                    violations.add(String.format(
                            "越层依赖: %s(%s) 依赖了 %s(%s) —— 该层不允许依赖此层",
                            module, levelName(moduleLevel),
                            target, levelName(targetLevel)));
                }            }
        }
        violations.addAll(findCycles(dependencies));
        return List.copyOf(violations);
    }

    /**
     * 判断某等级是否允许依赖另一等级。
     *
     * @param sourceLevel 依赖方等级
     * @param targetLevel 被依赖方等级
     * @return 允许时为 {@code true}
     */
    public static boolean isAllowedTarget(int sourceLevel, int targetLevel) {
        Set<Integer> allowed = ALLOWED_TARGET_LEVELS.get(sourceLevel);
        return allowed != null && allowed.contains(targetLevel);
    }

    /**
     * 取某等级允许依赖的全部等级。
     *
     * @param level 等级编号
     * @return 允许依赖的等级集合；等级未登记时返回空集合
     */
    public static Set<Integer> allowedTargetLevels(int level) {
        return ALLOWED_TARGET_LEVELS.getOrDefault(level, Set.of());
    }

    /**
     * 找出依赖图中的环。
     *
     * <p><b>为什么环要单独查</b>：
     * 「等级只允许向下」的规则本身已排除了大多数环 ——
     * 但环也可能来自<b>同一等级内部</b>（例如 L3 的 server 与 starter 互相依赖）。
     * 同等级内部的环不会触发越层判定，却同样会让模块边界失效。
     *
     * @param dependencies 模块名 → 直接依赖的模块名清单
     * @return 环的描述清单；无环时返回空列表
     */
    private static List<String> findCycles(Map<String, List<String>> dependencies) {
        List<String> cycles = new ArrayList<>();
        // 先把键归一化 —— 依赖图的键可能带 agent-platform- 前缀，
        // 而递归过程中用的是归一化后的短名，两者不一致会漏判环。
        Map<String, List<String>> normalizedGraph = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : dependencies.entrySet()) {
            normalizedGraph.put(normalize(entry.getKey()), entry.getValue());
        }
        Set<String> visited = new LinkedHashSet<>();
        Set<String> onPath = new LinkedHashSet<>();
        for (String module : normalizedGraph.keySet()) {
            detectCycle(module, normalizedGraph, visited, onPath, cycles);
        }
        return cycles;
    }

    /**
     * 深度优先地找环。
     *
     * @param module     当前模块
     * @param dependencies 依赖图
     * @param visited    已完整访问过的模块
     * @param onPath     当前递归路径上的模块
     * @param cycles     环的收集容器
     */
    private static void detectCycle(
            String module,
            Map<String, List<String>> dependencies,
            Set<String> visited,
            Set<String> onPath,
            List<String> cycles) {
        if (onPath.contains(module)) {
            cycles.add("依赖成环: " + String.join(" -> ", onPath) + " -> " + module);
            return;
        }
        if (!visited.add(module)) {
            return;
        }
        onPath.add(module);
        List<String> targets = dependencies.getOrDefault(module, List.of());
        for (String rawTarget : targets) {
            detectCycle(normalize(rawTarget), dependencies, visited, onPath, cycles);
        }
        onPath.remove(module);
    }

    /**
     * 归一化模块名 —— 去掉 {@code agent-platform-} 前缀与空白。
     *
     * @param moduleName 原始模块名
     * @return 归一化后的模块名
     */
    private static String normalize(String moduleName) {
        if (moduleName == null) {
            return "";
        }
        String trimmed = moduleName.trim();
        String prefix = "agent-platform-";
        if (trimmed.startsWith(prefix)) {
            return trimmed.substring(prefix.length());
        }
        return trimmed;
    }

    /**
     * 归一化模块名并保留前缀，供外部展示使用。
     *
     * @param moduleName 原始模块名
     * @return 归一化后的模块名（不含前缀）
     */
    public static String normalizeModuleName(String moduleName) {
        return normalize(moduleName);
    }
}
