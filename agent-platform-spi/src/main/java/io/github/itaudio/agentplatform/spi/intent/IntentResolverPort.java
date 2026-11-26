package io.github.itaudio.agentplatform.spi.intent;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.Map;

/**
 * 意图解析端口 —— 第 4 层（主智能体）的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体意图识别技术栈的类型
 * （规则引擎类型、模型 SDK 类型、NLU 框架类型）。
 * 换意图识别方案只换一个实现类，契约与调用方都不变。
 *
 * <p><b>「解析」与「执行」是分离的</b>：本端口只回答
 * 「用户这句话是什么意思、缺什么信息」，
 * 不回答「接下来做什么」——
 * 执行由编排层决定。混淆两者会让意图识别与业务动作绑死，
 * 于是「加一种意图」变成「改编排代码」。
 *
 * <p><b>置信度必须如实给出</b>：{@link IntentResolution#confidence()}
 * 供调用方决定「直接执行」还是「先澄清」——
 * 恒返回固定高值的实现会让澄清机制形同虚设。
 *
 * <p><b>降级必须显式可见</b>：降级实现（如纯规则兜底）
 * 通过 {@link #capability()} 的 {@link #DEGRADED} 维度如实声明。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface IntentResolverPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "intent.resolver";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 与 {@code PortImplementationDescriptor.degradation()} 形成<b>双重声明</b>：
     * 前者在注册期（装配期）可见，后者在运行期经端口本身可见。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持澄清槽位提取。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持槽位提取的实现仍可返回意图，
     * 但缺失槽位清单恒为空 ——
     * 调用方据此知道「没有槽位」是「真的不缺」还是「识别不出来」。
     */
    String SUPPORTS_SLOT_EXTRACTION = "supportsSlotExtraction";

    /**
     * 返回本实现的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义中不出现本标识；实现由部署配置决定。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 加载规则表。
     *
     * <p><b>为什么加载是端口职责而不是实现细节</b>：
     * 规则表是意图识别的<b>知识来源</b>，
     * 不同实现的知识来源形态不同（文件、数据库、配置中心、模型内嵌），
     * 但「意图识别前必须先有规则表」这条顺序是平台级的 ——
     * 平台因此能在装配期发现「规则表没加载」这类问题，
     * 而不是等到第一次识别失败。
     *
     * <p><b>实现必须幂等</b>：重复加载不得累积状态 ——
     * 装配期可能反复调用。
     *
     * @throws IntentResolverException 加载失败时抛出（错误须可定位：含实现标识与原因）
     */
    void loadRules();

    /**
     * 解析一句用户输入的意图。
     *
     * @param utterance 用户输入文本；不可为空白
     * @return 意图解析结果；不可为 {@code null}
     * @throws IllegalArgumentException 输入为空白时抛出
     * @throws IntentResolverException 解析失败时抛出（错误须可定位）
     */
    IntentResolution resolve(String utterance);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 意图解析端口的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：调用方需要区分
     * 「解析不出意图」（业务结果，可用兜底）与
     * 「规则表没加载 / 解析器内部故障」（技术故障，不可兜底）。
     * 若异常类型是某个技术栈的异常类型，这层判断就只能靠猜。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class IntentResolverException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明实现标识与原因）
         */
        public IntentResolverException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public IntentResolverException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 意图解析端口的常量集合 —— 供实现方引用，避免字面量散落。
     */
    final class Constants {

        /**
         * 私有构造 —— 本类是常量集合，不是可实例化的组件。
         */
        private Constants() {
        }

        /**
         * 兜底意图标识 —— 当没有任何规则匹配时使用。
         *
         * <p><b>为什么用常量而不是字面量</b>：
         * 「兜底」是编排层要识别的<b>状态</b>（走兜底分支而非正常分支），
         * 字面量一旦漂移，编排层的判断就会失效。
         */
        public static final String FALLBACK_INTENT = "__fallback__";

        /**
         * 置信度阈值 —— 低于此值认为需要澄清。
         *
         * <p><b>为什么是契约级常量而不是各实现自己定</b>：
         * 澄清是<b>平台行为</b>（问用户一句），
         * 阈值若由实现各自决定，同一句话在不同实现下会得到不同的交互行为 ——
         * 「换实现不改调用方」当场失效。
         */
        public static final double CLARIFICATION_THRESHOLD = 0.5d;

        /**
         * 规则表条目的结构 —— 意图标识、匹配模式与所需槽位。
         *
         * @param intentId   意图标识；不可为空白
         * @param patterns   匹配模式（按顺序逐一尝试）；不可为空
         * @param requiredSlots 所需槽位名清单；不可为 {@code null}
         */
        public record Rule(
                String intentId,
                List<String> patterns,
                List<String> requiredSlots) {

            /**
             * 规范化构造：校验必填字段并去除首尾空白。
             *
             * @throws IllegalArgumentException 任一字段非法时抛出
             */
            public Rule {
                if (intentId == null || intentId.isBlank()) {
                    throw new IllegalArgumentException("规则条目的意图标识不能为空");
                }
                if (patterns == null || patterns.isEmpty()) {
                    throw new IllegalArgumentException("规则条目的匹配模式不能为空: " + intentId);
                }
                // 先归一意图标识，再在 lambda 里引用 ——
                // lambda 只能捕获「实际上的 final」局部变量，
                // 而本构造器里 intentId 是被重新赋值的，
                // 直接在 lambda 中引用会编译失败。
                String normalizedIntentId = intentId.trim();
                patterns = patterns.stream()
                        .map(pattern -> {
                            if (pattern == null || pattern.isBlank()) {
                                throw new IllegalArgumentException(
                                        "规则条目的匹配模式不能为空白: " + normalizedIntentId);
                            }
                            return pattern.trim();
                        })
                        .toList();
                requiredSlots = requiredSlots == null ? List.of() : requiredSlots.stream()
                        .map(slot -> {
                            if (slot == null || slot.isBlank()) {
                                throw new IllegalArgumentException(
                                        "规则条目的槽位名不能为空白: " + normalizedIntentId);
                            }
                            return slot.trim();
                        })
                        .toList();
                intentId = normalizedIntentId;
            }
        }

        /**
         * 槽位值 —— 槽位名与取值。
         *
         * @param name  槽位名；不可为空白
         * @param value 槽位取值；不可为 {@code null}
         */
        public record Slot(String name, Object value) {

            /**
             * 规范化构造：校验槽位名并去除首尾空白。
             *
             * @throws IllegalArgumentException 槽位名为空白或取值为 {@code null} 时抛出
             */
            public Slot {
                if (name == null || name.isBlank()) {
                    throw new IllegalArgumentException("槽位名不能为空");
                }
                if (value == null) {
                    throw new IllegalArgumentException("槽位取值不能为空: " + name);
                }
                name = name.trim();
            }
        }

        /**
         * 规则表 —— 意图规则的有序集合。
         *
         * @param rules 规则条目清单；不可为 {@code null}
         */
        public record RuleTable(List<Rule> rules) {

            /**
             * 规范化构造：规则清单缺省时补齐为空列表并冻结。
             *
             * <p><b>为什么不用 {@code contains(null)} 判空元素</b>：
             * {@link List#of(Object...)} 返回的不可变列表在
             * {@code contains(null)} 时会抛 {@link NullPointerException}
             * （JDK 对不可变集合的刻意设计）——
             * 用它做判空检查，一个含空元素的清单就会以 NPE 而非
             * 可定位的 {@link IllegalArgumentException} 失败。
             * 这里改为逐元素判空。
             *
             * @throws IllegalArgumentException 含 {@code null} 元素时抛出
             */
            public RuleTable {
                if (rules != null) {
                    for (Rule rule : rules) {
                        if (rule == null) {
                            throw new IllegalArgumentException("规则条目清单不能含空元素");
                        }
                    }
                }
                rules = rules == null ? List.of() : List.copyOf(rules);
            }
        }

        /**
         * 构造一份规则表。
         *
         * @param rules 规则条目清单
         * @return 规则表
         */
        public static RuleTable ruleTable(List<Rule> rules) {
            return new RuleTable(rules);
        }

        /**
         * 构造一个槽位。
         *
         * @param name  槽位名
         * @param value 槽位取值
         * @return 槽位
         */
        public static Slot slot(String name, Object value) {
            return new Slot(name, value);
        }

        /**
         * 把槽位清单转为映射。
         *
         * <p><b>为什么提供这个便捷方法</b>：
         * 槽位在校验与断言里几乎总是以「名 → 值」的形式使用，
         * 每次手工转映射既啰嗦又容易漏掉重复名的处理。
         *
         * @param slots 槽位清单；可为 {@code null}
         * @return 槽位映射；保持清单顺序
         */
        public static Map<String, Object> slotMap(List<Slot> slots) {
            if (slots == null || slots.isEmpty()) {
                return Map.of();
            }
            java.util.LinkedHashMap<String, Object> mapped = new java.util.LinkedHashMap<>();
            for (Slot slot : slots) {
                mapped.put(slot.name(), slot.value());
            }
            return java.util.Collections.unmodifiableMap(mapped);
        }

        /**
         * 一次匹配的中间结果 —— 命中了哪条规则、命中强度多少、抓到了哪些槽位。
         *
         * <p><b>为什么把它放在契约层</b>：
         * 「匹配」是规则表意图识别的<b>通用形态</b> ——
         * 任何基于规则的实现都要产出「命中强度 + 槽位捕获」，
         * 这个中间结构是它们共享的词汇。
         * 放在契约层，各实现就不必各自定义一份同构的类型。
         *
         * @param confidence    命中强度；取值区间 {@code [0, 1]}
         * @param capturedSlots 捕获到的槽位（键为槽位名，值为捕获文本）
         */
        public record MatchOutcome(double confidence, Map<String, String> capturedSlots) {

            /**
             * 规范化构造：校验置信度并冻结槽位映射。
             *
             * @throws IllegalArgumentException 置信度越界或槽位映射含空键空值时抛出
             */
            public MatchOutcome {
                if (confidence < 0.0d || confidence > 1.0d || Double.isNaN(confidence)) {
                    throw new IllegalArgumentException("命中强度必须落在 [0, 1] 区间: " + confidence);
                }
                if (capturedSlots != null) {
                    for (Map.Entry<String, String> entry : capturedSlots.entrySet()) {
                        if (entry.getKey() == null || entry.getKey().isBlank()) {
                            throw new IllegalArgumentException("捕获槽位名不能为空");
                        }
                        if (entry.getValue() == null) {
                            throw new IllegalArgumentException(
                                    "捕获槽位取值不能为空: " + entry.getKey());
                        }
                    }
                }
                capturedSlots = capturedSlots == null
                        ? Map.of()
                        : java.util.Collections.unmodifiableMap(
                                new java.util.LinkedHashMap<>(capturedSlots));
            }
        }
    }
}
