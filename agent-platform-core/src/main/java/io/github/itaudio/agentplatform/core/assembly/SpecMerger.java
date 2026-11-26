package io.github.itaudio.agentplatform.core.assembly;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 声明式定义与代码式定义的<b>合并器</b>。
 *
 * <p><b>为什么要先合并再装配</b>：规格要求
 * 「代码补充的能力 SHALL 与声明式定义合并后共同参与装配」，
 * 且「合并后的能力集合 SHALL 与纯声明式装配遵循<b>相同的</b>依赖、冲突与顺序规则」。
 * 若代码补充的能力走<b>第二条</b>装配路径（先装配声明式的，再补装代码的），
 * 则依赖检测、冲突检测与排序都只在<b>各自那一半</b>上生效 ——
 * 代码补充的能力与声明式能力之间的冲突会被漏检，依赖也可能缺失。
 *
 * <p>因此本类的唯一职责是：<b>把两份声明合成一份 {@link AgentSpec}</b>，
 * 让装配器面对的始终是「一份完整定义」，
 * 走 {@link io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry}
 * 那一条装配路径。
 *
 * <p><b>合并规则</b>：
 * <ul>
 *   <li><b>能力</b>：按「声明式在前、代码式在后」的顺序合并；
 *       同一能力标识被两处声明时，<b>代码式的配置覆盖声明式的配置</b>，
 *       且只保留<b>一条</b>声明（不产生重复能力）。</li>
 *   <li><b>工具</b>：按标识去重；代码式工具覆盖同名声明式工具的权限策略与配置。</li>
 *   <li><b>身份 / 模型 / 提示词 / 会话策略 / 工作区 / 压缩策略</b>：
 *       以声明式为准；声明式未声明时取代码式补充的值。</li>
 * </ul>
 *
 * <p><b>「代码式配置覆盖声明式」的理由</b>：代码是更具体、更贴近运行的一侧，
 * 它可以表达声明式格式表达不了的细节；声明式是可评审、可版本化的一侧。
 * 让代码覆盖声明，等于让「更具体的表达」胜出，且保留声明作为缺省。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class SpecMerger {

    /** 代码式补充的智能体缺省名称。 */
    private static final String DEFAULT_CODE_AGENT_NAME = "code-supplied-agent";

    /** 代码式补充的智能体缺省版本。 */
    private static final String DEFAULT_CODE_AGENT_VERSION = "1.0.0";

    /** 代码式补充的智能体缺省模型标识。 */
    private static final String DEFAULT_CODE_MODEL = "default";

    private SpecMerger() {
    }

    /**
     * 合并声明式定义与代码式补充。
     *
     * @param declarative 声明式定义（可为空）
     * @param supplement  代码式补充（可为空）
     * @return 合并后的定义；两者都无内容时返回 {@code null}
     */
    public static AgentSpec merge(AgentSpec declarative, CodeSpecSupplement supplement) {
        if (supplement == null || supplement.isEmpty()) {
            return declarative;
        }
        if (declarative == null) {
            return codeOnly(supplement);
        }
        return new AgentSpec(
                declarative.apiVersion(),
                declarative.kind(),
                declarative.metadata(),
                declarative.model(),
                declarative.sysPrompt(),
                // 能力清单必须**真的合并** —— 漏掉这一步会让代码补充的能力
                // 在装配期彻底消失：装配器只认合并结果，
                // 代码式的补充会静默丢失（而这正是 7.4/7.5 要防的事）。
                mergeCapabilities(declarative.capabilities(), supplement.capabilityList()),
                mergeTools(declarative.tools(), supplement.toolList()),
                declarative.integrations(),
                declarative.subAgents(),
                declarative.sessionPolicy(),
                declarative.workspace(),
                declarative.compaction());
    }

    /**
     * 合并能力声明清单 —— 同标识时后者的配置覆盖前者。
     *
     * @param declarative 声明式清单
     * @param code        代码式清单
     * @return 合并后的清单（保持声明式在前、代码式在后的顺序）
     */
    public static List<CapabilitySpec> mergeCapabilities(
            List<CapabilitySpec> declarative, List<CapabilitySpec> code) {
        Map<String, CapabilitySpec> merged = new LinkedHashMap<>();
        if (declarative != null) {
            for (CapabilitySpec capability : declarative) {
                if (capability != null && capability.id() != null) {
                    merged.put(capability.id(), capability);
                }
            }
        }
        if (code != null) {
            for (CapabilitySpec capability : code) {
                if (capability != null && capability.id() != null) {
                    merged.put(capability.id(), capability);
                }
            }
        }
        return List.copyOf(merged.values());
    }

    /**
     * 合并工具声明清单 —— 同标识时后者的权限策略与配置覆盖前者。
     *
     * @param declarative 声明式清单
     * @param code        代码式清单
     * @return 合并后的清单
     */
    public static List<ToolSpec> mergeTools(List<ToolSpec> declarative, List<ToolSpec> code) {
        Map<String, ToolSpec> merged = new LinkedHashMap<>();
        if (declarative != null) {
            for (ToolSpec tool : declarative) {
                if (tool != null && tool.id() != null) {
                    merged.put(tool.id(), tool);
                }
            }
        }
        if (code != null) {
            for (ToolSpec tool : code) {
                if (tool != null && tool.id() != null) {
                    merged.put(tool.id(), tool);
                }
            }
        }
        return List.copyOf(merged.values());
    }

    /**
     * 只有代码式补充时的合成定义。
     *
     * <p>装配器要求定义带身份标识（否则无法审计），
     * 因此这里补一份最小身份元数据，而不是让装配器报错。
     *
     * @param supplement 代码式补充
     * @return 合成后的定义
     */
    private static AgentSpec codeOnly(CodeSpecSupplement supplement) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata(
                        DEFAULT_CODE_AGENT_NAME,
                        DEFAULT_CODE_AGENT_VERSION,
                        "由代码补充的能力装配出的智能体",
                        null),
                new ModelSpec(DEFAULT_CODE_MODEL, DEFAULT_CODE_MODEL, Map.of()),
                null,
                supplement.capabilityList(),
                supplement.toolList(),
                List.of(),
                List.of(),
                SessionPolicy.defaults(),
                null,
                null);
    }
}
