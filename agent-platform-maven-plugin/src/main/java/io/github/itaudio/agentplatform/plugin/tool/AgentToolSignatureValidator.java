package io.github.itaudio.agentplatform.plugin.tool;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 工具方法签名与参数定义的校验器。
 *
 * <p><b>校验什么</b>（tasks.md 8.5 的第三类非法输入）：
 * <ol>
 *   <li>方法标注了 {@link AgentTool}；</li>
 *   <li>方法为 {@code public}、实例方法（非 {@code static}）；</li>
 *   <li>工具标识非空；</li>
 *   <li><b>每个参数都标注了 {@code @Parameter}</b>（否则「缺少参数定义」）；</li>
 *   <li>每个参数的 {@code @Parameter.name()} 非空且<b>在方法内唯一</b>；</li>
 *   <li>每个参数的 {@code @Parameter.type()} 落在 {@link ParameterTypes#ALLOWED} 内；</li>
 *   <li>方法的 Java 形参类型与声明的 {@code @Parameter.type()} <b>语义相符</b>
 *       （声明 {@code string} 却用 {@code int} 形参 → 非法）。</li>
 * </ol>
 *
 * <p><b>错误必须可定位</b>：每条违规都携带
 * 「工具类全名 + 方法名 + 参数序号/参数名」，
 * 而不是笼统地说「工具不合法」。
 *
 * <p><b>零技术栈类型</b>：只用 JDK 反射，不依赖任何框架类型。
 */
public final class AgentToolSignatureValidator {

    private AgentToolSignatureValidator() {
    }

    /**
     * 校验一个工具类。
     *
     * @param toolClass 工具类
     * @return 违规项列表；合法时返回空列表
     */
    public static List<ToolViolation> validate(Class<?> toolClass) {
        List<ToolViolation> violations = new ArrayList<>();
        if (toolClass == null) {
            violations.add(new ToolViolation("<null>", "<null>", "工具类不能为空"));
            return violations;
        }
        validate(toolClass, violations);
        return violations;
    }

    /**
     * 校验一个工具类，收集违规项。
     *
     * @param toolClass 工具类
     * @param violations 违规项收集器
     */
    public static void validate(Class<?> toolClass, List<ToolViolation> violations) {
        String className = toolClass.getName();

        List<Method> declaredTools = new ArrayList<>();
        for (Method method : toolClass.getDeclaredMethods()) {
            if (method.isAnnotationPresent(AgentTool.class)) {
                declaredTools.add(method);
            }
        }

        if (declaredTools.isEmpty()) {
            violations.add(new ToolViolation(
                    className, "<class>", "工具类中没有任何标注了 @AgentTool 的方法"));
            return;
        }

        Set<String> toolIds = new LinkedHashSet<>();
        for (Method method : declaredTools) {
            validateMethod(toolClass, method, toolIds, violations);
        }
    }

    /**
     * 校验单个工具方法。
     *
     * @param toolClass 工具类
     * @param method 方法
     * @param toolIds 已声明的工具标识集合（用于查重）
     * @param violations 违规项收集器
     */
    private static void validateMethod(
            Class<?> toolClass,
            Method method,
            Set<String> toolIds,
            List<ToolViolation> violations) {
        String className = toolClass.getName();
        String methodName = method.getName();

        if (!Modifier.isPublic(method.getModifiers())) {
            violations.add(new ToolViolation(
                    className, methodName, "工具方法必须是 public，否则平台无法调用"));
        }
        if (Modifier.isStatic(method.getModifiers())) {
            violations.add(new ToolViolation(
                    className, methodName, "工具方法不得是 static —— 工具实例由平台创建"));
        }
        if (Modifier.isAbstract(method.getModifiers())) {
            violations.add(new ToolViolation(
                    className, methodName, "工具方法不得是 abstract —— 必须有可调用的实现"));
        }

        AgentTool annotation = method.getAnnotation(AgentTool.class);
        String toolId = annotation.value() == null || annotation.value().isBlank()
                ? methodName
                : annotation.value();
        if (toolId.isBlank()) {
            violations.add(new ToolViolation(
                    className, methodName, "工具标识不能为空"));
        } else if (!toolIds.add(toolId)) {
            violations.add(new ToolViolation(
                    className, methodName, "工具标识重复: " + toolId));
        }

        java.lang.reflect.Parameter[] parameters = method.getParameters();
        Set<String> parameterNames = new LinkedHashSet<>();
        for (int index = 0; index < parameters.length; index++) {
            java.lang.reflect.Parameter parameter = parameters[index];
            io.github.itaudio.agentplatform.plugin.tool.Parameter declared =
                    parameter.getAnnotation(io.github.itaudio.agentplatform.plugin.tool.Parameter.class);
            if (declared == null) {
                violations.add(new ToolViolation(
                        className,
                        methodName,
                        "第 " + (index + 1) + " 个参数缺少 @Parameter 声明（缺少参数定义）"));
                continue;
            }
            if (declared.name() == null || declared.name().isBlank()) {
                violations.add(new ToolViolation(
                        className,
                        methodName,
                        "第 " + (index + 1) + " 个参数的 @Parameter.name() 不能为空"));
            } else if (!parameterNames.add(declared.name())) {
                violations.add(new ToolViolation(
                        className,
                        methodName,
                        "参数名重复: " + declared.name() + "（模型按参数名传参，重名会导致歧义）"));
            }
            if (!ParameterTypes.isAllowed(declared.type())) {
                violations.add(new ToolViolation(
                        className,
                        methodName,
                        "第 " + (index + 1) + " 个参数的参数类型非法: " + declared.type()
                                + "，允许的取值: " + ParameterTypes.ORDERED));
            } else if (!isCompatible(declared.type(), parameter.getType())) {
                violations.add(new ToolViolation(
                        className,
                        methodName,
                        "第 " + (index + 1) + " 个参数声明的类型为 " + declared.type()
                                + "，与实际的 Java 形参类型 " + parameter.getType().getSimpleName()
                                + " 不符"));
            }
        }
    }

    /**
     * 判断声明的参数类型与 Java 形参类型是否语义相符。
     *
     * @param declaredType 声明的参数类型
     * @param javaType Java 形参类型
     * @return 是否相符
     */
    private static boolean isCompatible(String declaredType, Class<?> javaType) {
        return switch (declaredType) {
            case ParameterTypes.STRING -> javaType == String.class || javaType == CharSequence.class;
            case ParameterTypes.INTEGER -> javaType == int.class
                    || javaType == Integer.class
                    || javaType == long.class
                    || javaType == Long.class;
            case ParameterTypes.NUMBER -> javaType == double.class
                    || javaType == Double.class
                    || javaType == float.class
                    || javaType == Float.class
                    || javaType == int.class
                    || javaType == Integer.class
                    || javaType == long.class
                    || javaType == Long.class;
            case ParameterTypes.BOOLEAN -> javaType == boolean.class || javaType == Boolean.class;
            case ParameterTypes.OBJECT -> javaType == Object.class
                    || java.util.Map.class.isAssignableFrom(javaType);
            case ParameterTypes.ARRAY -> javaType.isArray() || javaType == java.util.List.class;
            default -> false;
        };
    }
}
