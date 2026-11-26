package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.plugin.tool.AgentToolSignatureValidator;
import io.github.itaudio.agentplatform.plugin.tool.ToolViolation;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import io.github.itaudio.agentplatform.spec.SpecViolation;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 智能体定义的前置校验器 —— {@code agent:validate} 的实现内核。
 *
 * <p><b>三类非法输入（tasks.md 8.5）</b>：
 * <ol>
 *   <li><b>结构非法</b> —— 定义文件本身格式错误、含未知字段、必填缺失。
 *       由 {@link AgentSpecParser#parseStrict(String)} 判定 —— <b>复用</b>既有解析器，
 *       不另写一套规则，于是「YAML 入口放行、插件拒绝」的分叉不可能发生；</li>
 *   <li><b>能力标识不可识别</b> —— 声明的能力标识不在契约全表内。
 *       判定依据是 {@link CapabilityConfigSchema#CAPABILITY_IDS}（唯一来源）；</li>
 *   <li><b>工具方法签名与参数定义非法</b> —— 由
 *       {@link AgentToolSignatureValidator} 判定。</li>
 * </ol>
 *
 * <p><b>为什么把校验内核从 Mojo 里抽出来</b>：
 * Mojo 依赖 Maven 运行时（{@code MavenProject} 等），
 * 很难在单元测试里驱动。内核只依赖 JDK 与平台自身类型，
 * 于是三类非法输入都能用<b>纯单元测试</b>覆盖，
 * Mojo 只负责把内核的结论翻译成构建失败。
 */
public final class AgentDefinitionValidator {

    private AgentDefinitionValidator() {
    }

    /**
     * 校验定义文件文本。
     *
     * @param yaml 定义文件文本
     * @return 校验结论
     */
    public static ValidationResult validateDefinition(String yaml) {
        return validate(yaml, List.of());
    }

    /**
     * 校验定义文件文本与工具类。
     *
     * @param yaml 定义文件文本
     * @param toolClasses 业务工具类
     * @return 校验结论
     */
    public static ValidationResult validate(String yaml, List<Class<?>> toolClasses) {
        List<SpecViolation> violations = new ArrayList<>(AgentSpecParser.parseStrict(yaml));

        AgentSpec spec = null;
        if (violations.isEmpty()) {
            // parseStrict 通过即代表可解析 —— 再解析一次只为拿到结构化定义。
            spec = AgentSpecParser.parse(yaml);
        }

        // 能力标识检查**独立于**解析结果：
        // 即使定义因别的原因（如缺必填字段）解析失败，能力标识的问题也必须一并报出 ——
        // 否则用户要修好几轮才能看到全部问题。
        List<SpecViolation> capabilityViolations = unknownCapabilityIds(yaml);
        Set<String> existing = new LinkedHashSet<>();
        for (SpecViolation violation : violations) {
            existing.add(violation.field() + "|" + violation.message());
        }
        for (SpecViolation violation : capabilityViolations) {
            String key = violation.field() + "|" + violation.message();
            if (existing.add(key)) {
                violations.add(violation);
            }
        }

        List<ToolViolation> toolViolations = new ArrayList<>();
        for (Class<?> toolClass : toolClasses) {
            AgentToolSignatureValidator.validate(toolClass, toolViolations);
        }

        return new ValidationResult(spec, List.copyOf(violations), List.copyOf(toolViolations));
    }

    /**
     * 找出不在契约全表内的能力标识。
     *
     * <p><b>为什么独立于解析结果</b>：{@code AgentSpecParser} 已经用
     * {@code SpecValidator} 校验过能力标识可识别性，但它报出的消息<b>不含允许取值集合</b>。
     * 本方法补上「允许的取值」这一段，让用户不用去翻文档就知道该填什么。
     *
     * <p>解析失败时（定义本身有结构问题）用<b>词法扫描</b>兜底 ——
     * 从 YAML 文本里粗略取出 {@code - id: xxx} 形态的能力标识，
     * 这样「定义有错 + 能力标识也错」时两类问题会一起报出。
     *
     * @param yaml 定义文件文本
     * @return 违规项列表
     */
    private static List<SpecViolation> unknownCapabilityIds(String yaml) {
        List<SpecViolation> violations = new ArrayList<>();

        for (String capabilityId : capabilityIdsInCapabilitiesSection(yaml)) {
            if (CapabilityConfigSchema.isKnownCapability(capabilityId)) {
                continue;
            }
            violations.add(new SpecViolation(
                    "capabilities.id",
                    "能力标识不可识别: " + capabilityId + "，允许的取值: "
                            + CapabilityConfigSchema.CAPABILITY_IDS));
        }
        return violations;
    }

    /**
     * 取出 {@code capabilities:} 段落里的能力标识。
     *
     * <p><b>为什么必须限定在 capabilities 段落内</b>：
     * {@code tools:} 段落里的 {@code - id: query-order} 也是同样的形态，
     * 若不限定段落，工具标识会被当成能力标识误判为「不可识别」——
     * 一条完全错误的报错比没有报错更糟。
     *
     * @param yaml 定义文件文本
     * @return 能力标识列表
     */
    private static List<String> capabilityIdsInCapabilitiesSection(String yaml) {
        List<String> capabilityIds = new ArrayList<>();
        if (yaml == null) {
            return capabilityIds;
        }
        boolean inCapabilities = false;
        for (String rawLine : yaml.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            // 顶层键（无缩进）—— capabilities 段落由此开始/结束。
            if (!Character.isWhitespace(rawLine.charAt(0))) {
                inCapabilities = line.startsWith("capabilities:");
                continue;
            }
            if (!inCapabilities) {
                continue;
            }
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("^-\\s*id\\s*:\\s*(\\S+)\\s*$")
                    .matcher(line);
            if (matcher.find()) {
                capabilityIds.add(matcher.group(1));
            }
        }
        return capabilityIds;
    }

    /**
     * 校验结论。
     *
     * @param spec 解析出的智能体定义；解析失败时为 {@code null}
     * @param specViolations 定义层面的违规项
     * @param toolViolations 工具层面的违规项
     */
    public record ValidationResult(
            AgentSpec spec,
            List<SpecViolation> specViolations,
            List<ToolViolation> toolViolations) {

        /**
         * 返回是否全部通过。
         *
         * @return 是否有违规
         */
        public boolean valid() {
            return specViolations.isEmpty() && toolViolations.isEmpty();
        }

        /**
         * 返回可定位的错误清单。
         *
         * <p>每条都带<b>位置或类名+方法名</b> —— 用户据此能直接跳到出错的文件与行。
         *
         * @return 错误描述列表；全部通过时返回空列表
         */
        public List<String> describe() {
            List<String> descriptions = new ArrayList<>();
            for (SpecViolation violation : specViolations) {
                String position = violation.line() == null
                        ? ""
                        : " (行 " + violation.line()
                                + (violation.column() == null ? "" : ", 列 " + violation.column()) + ")";
                String field = violation.field() == null || violation.field().isBlank()
                        ? "定义"
                        : violation.field();
                descriptions.add(field + position + ": " + violation.message());
            }
            for (ToolViolation violation : toolViolations) {
                descriptions.add(violation.describe());
            }
            return List.copyOf(descriptions);
        }
    }
}
