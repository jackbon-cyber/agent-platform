package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.core.capability.knowledge.RagCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpClientCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpServerCapability;
import io.github.itaudio.agentplatform.core.capability.memory.EpisodicMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.mindstate.MindStateCapability;
import io.github.itaudio.agentplatform.core.capability.multiagent.MultiAgentCapability;
import io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillCapability;
import io.github.itaudio.agentplatform.core.capability.tracing.TracingCapability;
import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 能力实现清单 —— 本仓库**已实现**的能力类。
 *
 * <p><b>为什么需要这份清单</b>：
 * 能力标识全表（15 项）是**契约**，其中一部分标识（如 {@code rag.ontology}、
 * {@code toolsearch}）
 * 已登记但<b>尚无能力实现</b> —— 它们按「登记 ≠ 已实现」的范式处理，
 * 文档须诚实标注，声明它们会在装配期得到可定位错误。
 *
 * <p><b>该范式不是常态，是待办</b>：{@code multiagent} 曾长期停留在这个状态 ——
 * spec 层能解析能校验，装配期却报「能力未注册」。它现已补齐实现，
 * 不再走「登记 ≠ 已实现」通道。
 *
 * <p>本清单是「**哪些标识已有实现**」的唯一来源。
 * {@code ConfigKeyEffectivenessGuardTest} 用它把 schema 的键分成三类：
 * <ul>
 *   <li><b>已实现能力的键</b> → 必须能在实现侧找到生效声明（否则违规）；</li>
 *   <li><b>未实现能力的键</b> → 走「登记 ≠ 已实现」通道，不判违规；</li>
 *   <li><b>实现声明了但 schema 没有</b> → 违规（声明了却无处可配）。</li>
 * </ul>
 *
 * <p><b>新增能力时必须同步本清单</b>：新增能力实现却不登记到这里，
 * 它在 schema 里的键会被归入「未实现」通道而逃过守护 ——
 * 所以本清单与 schema 的交叉校验也是守护的一部分。
 *
 * <p><b>零框架依赖</b>：只用 JDK 反射与 {@link Set}。
 */
public final class ImplementedCapabilities {

    /**
     * 本仓库已实现的能力类。
     *
     * <p>顺序即声明顺序，便于测试输出的可读性。
     */
    public static final List<Class<? extends AgentCapability>> IMPLEMENTED = List.of(
            ShortTermMemoryCapability.class,
            WorkingMemoryCapability.class,
            LongTermMemoryCapability.class,
            EpisodicMemoryCapability.class,
            RagCapability.class,
            // 心智状态能力 —— 对用户当下状态的推断判断，与情景记忆（发生过的事）分属不同层。
            MindStateCapability.class,
            SandboxCapability.class,
            TracingCapability.class,
            PermissionCapability.class,
            SkillCapability.class,
            // Task 6：MCP 客户端能力与 MCP 服务端扩展接入点。
            McpClientCapability.class,
            McpServerCapability.class,
            // 多智能体编排能力 —— 装配期把子智能体声明转换为框架声明并注入构建器。
            MultiAgentCapability.class);

    /** 能力类中「生效配置键集合」常量的字段名。 */
    public static final String EFFECTIVE_CONFIG_KEYS_FIELD = "EFFECTIVE_CONFIG_KEYS";

    /** 能力类中「待生效配置键集合」常量的字段名。 */
    public static final String PENDING_CONFIG_KEYS_FIELD = "PENDING_CONFIG_KEYS";

    private ImplementedCapabilities() {
    }

    /**
     * 返回「能力标识 → 能力实现类」的映射。
     *
     * @return 映射；按 {@link #IMPLEMENTED} 的声明顺序
     */
    public static Map<String, Class<? extends AgentCapability>> byCapabilityId() {
        Map<String, Class<? extends AgentCapability>> mapping = new LinkedHashMap<>();
        for (Class<? extends AgentCapability> capabilityClass : IMPLEMENTED) {
            mapping.put(capabilityIdOf(capabilityClass), capabilityClass);
        }
        return mapping;
    }

    /**
     * 返回「能力标识 → 该能力生效的配置键集合」的映射。
     *
     * <p>生效键经<b>反射</b>读取 {@code EFFECTIVE_CONFIG_KEYS} 常量 ——
     * 刻意不实例化能力：部分能力没有无参构造器，且实例化不是读取声明的必要条件。
     *
     * @return 映射
     */
    public static Map<String, Set<String>> effectiveConfigKeysByCapabilityId() {
        Map<String, Set<String>> mapping = new LinkedHashMap<>();
        for (Class<? extends AgentCapability> capabilityClass : IMPLEMENTED) {
            mapping.put(capabilityIdOf(capabilityClass), readEffectiveConfigKeys(capabilityClass));
        }
        return mapping;
    }

    /**
     * 反射读取能力类的 {@code EFFECTIVE_CONFIG_KEYS} 常量。
     *
     * @param capabilityClass 能力类
     * @return 生效配置键集合
     */
    public static Set<String> readEffectiveConfigKeys(Class<? extends AgentCapability> capabilityClass) {
        if (!ConfigKeyAwareCapability.class.isAssignableFrom(capabilityClass)) {
            throw new IllegalStateException(
                    "已实现的能力必须声明其生效配置键（实现 ConfigKeyAwareCapability）: "
                            + capabilityClass.getName());
        }
        try {
            Field field = capabilityClass.getField(EFFECTIVE_CONFIG_KEYS_FIELD);
            if (!Modifier.isStatic(field.getModifiers()) || !Modifier.isPublic(field.getModifiers())) {
                throw new IllegalStateException(
                        EFFECTIVE_CONFIG_KEYS_FIELD + " 必须是 public static 常量: "
                                + capabilityClass.getName());
            }
            Object value = field.get(null);
            if (!(value instanceof Set<?> set)) {
                throw new IllegalStateException(
                        EFFECTIVE_CONFIG_KEYS_FIELD + " 必须是 Set 常量: " + capabilityClass.getName());
            }
            Set<String> keys = new LinkedHashSet<>();
            for (Object element : set) {
                keys.add(String.valueOf(element));
            }
            return Set.copyOf(keys);
        } catch (NoSuchFieldException exception) {
            throw new IllegalStateException(
                    "已实现的能力必须声明 public static final Set<String> "
                            + EFFECTIVE_CONFIG_KEYS_FIELD + ": " + capabilityClass.getName(),
                    exception);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException(
                    "无法读取 " + EFFECTIVE_CONFIG_KEYS_FIELD + ": " + capabilityClass.getName(),
                    exception);
        }
    }

    /**
     * 返回「能力标识 → 该能力<b>待生效</b>的配置键集合」的映射。
     *
     * <p><b>待生效</b>指：键已在 schema 中登记（契约锁定，不得增删），
     * 但因功能推迟而<b>暂时没有可生效的对象</b> ——
     * 例如 {@code mcp.server} 的两个超时键：服务端端点属 P3 未实现，
     * 没有服务端端点就没有被施加的那个超时。
     *
     * <p><b>「校验通过」不等于「生效」</b>：若把这类键算进生效集合，
     * 键集合比对就会通过，而键实际从不改变任何行为 ——
     * 正是 R-T5-5 要防的缺陷形态。
     *
     * @return 映射；未声明待生效键的能力对应空集合
     */
    public static Map<String, Set<String>> pendingConfigKeysByCapabilityId() {
        Map<String, Set<String>> mapping = new LinkedHashMap<>();
        for (Class<? extends AgentCapability> capabilityClass : IMPLEMENTED) {
            mapping.put(capabilityIdOf(capabilityClass), readPendingConfigKeys(capabilityClass));
        }
        return mapping;
    }

    /**
     * 反射读取能力类的 {@code PENDING_CONFIG_KEYS} 常量。
     *
     * <p>常量<b>可选</b>：绝大多数能力没有待生效键，
     * 没有该常量时返回空集合而非报错。
     *
     * @param capabilityClass 能力类
     * @return 待生效配置键集合；未声明时返回空集合
     */
    public static Set<String> readPendingConfigKeys(Class<? extends AgentCapability> capabilityClass) {
        try {
            Field field = capabilityClass.getField(PENDING_CONFIG_KEYS_FIELD);
            if (!Modifier.isStatic(field.getModifiers()) || !Modifier.isPublic(field.getModifiers())) {
                throw new IllegalStateException(
                        PENDING_CONFIG_KEYS_FIELD + " 必须是 public static 常量: "
                                + capabilityClass.getName());
            }
            Object value = field.get(null);
            if (!(value instanceof Set<?> set)) {
                throw new IllegalStateException(
                        PENDING_CONFIG_KEYS_FIELD + " 必须是 Set 常量: " + capabilityClass.getName());
            }
            Set<String> keys = new LinkedHashSet<>();
            for (Object element : set) {
                keys.add(String.valueOf(element));
            }
            return Set.copyOf(keys);
        } catch (NoSuchFieldException exception) {
            // 未声明待生效键 —— 绝大多数能力的正常状态。
            return Set.of();
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException(
                    "无法读取 " + PENDING_CONFIG_KEYS_FIELD + ": " + capabilityClass.getName(),
                    exception);
        }
    }

    /**
     * 返回契约全表中**尚未实现**的能力标识集合。
     *
     * @return 未实现的能力标识
     */
    public static Set<String> notYetImplementedCapabilityIds() {
        Set<String> implemented = new LinkedHashSet<>(byCapabilityId().keySet());
        Set<String> notYetImplemented = new LinkedHashSet<>();
        for (String capabilityId : CapabilityConfigSchema.CAPABILITY_IDS) {
            if (!implemented.contains(capabilityId)) {
                notYetImplemented.add(capabilityId);
            }
        }
        return Set.copyOf(notYetImplemented);
    }

    /**
     * 读取能力类的标识常量 —— 不实例化即可取到。
     *
     * @param capabilityClass 能力类
     * @return 能力标识
     */
    private static String capabilityIdOf(Class<? extends AgentCapability> capabilityClass) {
        try {
            Field field = capabilityClass.getField("CAPABILITY_ID");
            Object value = field.get(null);
            return String.valueOf(value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "能力类必须声明 public static final String CAPABILITY_ID: "
                            + capabilityClass.getName(),
                    exception);
        }
    }
}
