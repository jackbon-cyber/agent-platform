package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AgentSpec 校验器。
 */
public final class SpecValidator {

    private static final Set<String> PERMISSION_POLICIES = Set.of("ALLOW", "DENY", "REQUIRE_APPROVAL");
    private final Set<String> knownCapabilityIds;
    private final boolean useContractTable;
    private final ObjectMapper objectMapper;

    /**
     * 使用契约全表（{@link CapabilityConfigSchema#CAPABILITY_IDS}）构造校验器。
     *
     * <p>能力标识的单一来源是 {@link CapabilityConfigSchema}，本构造器是其默认用法；
     * 如需针对自定义能力集校验，使用 {@link #SpecValidator(Set)}。
     */
    public SpecValidator() {
        this(CapabilityConfigSchema.CAPABILITY_IDS, true);
    }

    /**
     * 使用指定的能力标识集合构造校验器。
     *
     * @param knownCapabilityIds 已知能力标识集合；为空表示不识别任何能力标识
     */
    public SpecValidator(Set<String> knownCapabilityIds) {
        this(knownCapabilityIds, false);
    }

    private SpecValidator(Set<String> knownCapabilityIds, boolean useContractTable) {
        this.knownCapabilityIds = Set.copyOf(knownCapabilityIds);
        this.useContractTable = useContractTable;
        this.objectMapper = new ObjectMapper()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    /**
     * 判断能力标识是否可识别。
     *
     * <p>默认构造器下以契约全表（{@link CapabilityConfigSchema#CAPABILITY_IDS}）为唯一依据；
     * 显式注入能力集时以注入集合为依据。
     *
     * @param capabilityId 能力标识
     * @return 是否为可识别的能力标识
     */
    public boolean isKnownCapability(String capabilityId) {
        if (useContractTable) {
            return CapabilityConfigSchema.isKnownCapability(capabilityId);
        }
        return knownCapabilityIds.contains(capabilityId);
    }

    /**
     * 反序列化 AgentSpec JSON，并在遇到未知字段时保留字段名与行列定位信息。
     *
     * @param json AgentSpec JSON 文本
     * @return 反序列化后的 AgentSpec
     * @throws SpecValidationException JSON 非法或含未知字段时抛出，violations 携带字段路径与行号
     */
    public AgentSpec readSpec(String json) throws SpecValidationException {
        try {
            return objectMapper.readValue(json, AgentSpec.class);
        } catch (JsonProcessingException exception) {
            throw new SpecValidationException(
                    "AgentSpec 反序列化失败: " + exception.getOriginalMessage(),
                    List.of(toViolation(exception)));
        }
    }

    /**
     * 校验 AgentSpec 的语义合法性。
     *
     * @param spec 待校验的智能体声明
     * @return 全部违规项；无违规时返回空列表
     */
    public List<SpecViolation> validate(AgentSpec spec) {
        List<SpecViolation> violations = new ArrayList<>();
        validateRequired(spec, violations);
        validateVersion(spec, violations);
        validateModel(spec, violations);
        validateTools(spec, violations);
        validateCapabilities(spec, violations);
        validateIntegrations(spec, violations);
        validateSubAgents(spec, violations);
        validateSessionPolicy(spec, violations);
        validateWorkspaceAndCompaction(spec, violations);
        return List.copyOf(violations);
    }

    private static SpecViolation toViolation(JsonProcessingException exception) {
        String path = null;
        if (exception instanceof com.fasterxml.jackson.databind.JsonMappingException mappingException) {
            path = mappingException.getPathReference();
        }
        String field = path == null || path.isBlank() ? "json" : path;
        Integer line = null;
        if (exception.getLocation() != null) {
            line = exception.getLocation().getLineNr();
        }
        return new SpecViolation(field, exception.getOriginalMessage(), line);
    }

    private void validateRequired(AgentSpec spec, List<SpecViolation> violations) {
        if (spec.model() == null) {
            // model 整体缺失时只报一条，避免产出指向不存在父节点的两条重复违规。
            violations.add(new SpecViolation("model", "model 模型声明不能为空"));
        } else {
            if (isBlank(spec.model().provider())) {
                violations.add(new SpecViolation("model.provider", "model.provider 模型标识不能为空"));
            }
            if (isBlank(spec.model().model())) {
                violations.add(new SpecViolation("model.model", "model.model 模型名称不能为空"));
            }
        }
        if (spec.metadata() == null || isBlank(spec.metadata().name())) {
            violations.add(new SpecViolation("metadata.name", "metadata.name 名称不能为空"));
        }
        if (spec.metadata() == null || isBlank(spec.metadata().version())) {
            violations.add(new SpecViolation("metadata.version", "metadata.version 版本不能为空"));
        }
    }

    private void validateVersion(AgentSpec spec, List<SpecViolation> violations) {
        if (spec.metadata() != null && !isBlank(spec.metadata().version())
                && !SpecVersion.isSemanticVersion(spec.metadata().version())) {
            violations.add(new SpecViolation(
                    "metadata.version",
                    "metadata.version 版本号必须符合语义化版本格式: " + spec.metadata().version()));
        }
    }

    /**
     * 校验工作区声明与上下文压缩策略（可选段落）。
     *
     * <p>二者都是<b>可选</b>段落 —— 未声明不报错。
     * 声明了但取值非法则拒绝：工作区模式不得为空白字符串，
     * 压缩策略的两个数值必须为正数。
     *
     * @param spec       智能体定义
     * @param violations 违规项收集器
     */
    private void validateWorkspaceAndCompaction(AgentSpec spec, List<SpecViolation> violations) {
        WorkspaceSpec workspace = spec.workspace();
        if (workspace != null) {
            if (workspace.mode() != null && workspace.mode().isBlank()) {
                violations.add(new SpecViolation(
                        "workspace.mode", "workspace.mode 工作区模式不能为空白字符串"));
            }
            if (workspace.path() != null && workspace.path().isBlank()) {
                violations.add(new SpecViolation(
                        "workspace.path", "workspace.path 工作区路径不能为空白字符串"));
            }
        }
        CompactionSpec compaction = spec.compaction();
        if (compaction != null) {
            if (compaction.triggerMessages() != null && compaction.triggerMessages() <= 0) {
                violations.add(new SpecViolation(
                        "compaction.triggerMessages",
                        "compaction.triggerMessages 触发压缩的消息条数必须为正数: "
                                + compaction.triggerMessages()));
            }
            if (compaction.keepMessages() != null && compaction.keepMessages() <= 0) {
                violations.add(new SpecViolation(
                        "compaction.keepMessages",
                        "compaction.keepMessages 压缩后保留的消息条数必须为正数: "
                                + compaction.keepMessages()));
            }
            if (compaction.triggerMessages() != null && compaction.keepMessages() != null
                    && compaction.keepMessages() > compaction.triggerMessages()) {
                violations.add(new SpecViolation(
                        "compaction.keepMessages",
                        "compaction.keepMessages 保留的消息条数不能大于触发条数: "
                                + compaction.keepMessages() + " > " + compaction.triggerMessages()));
            }
            if (compaction.triggerTokens() != null && compaction.triggerTokens() <= 0) {
                violations.add(new SpecViolation(
                        "compaction.triggerTokens",
                        "compaction.triggerTokens 触发压缩的 Token 预算必须为正数: "
                                + compaction.triggerTokens()));
            }
            if (compaction.keepRecentUserMessages() != null
                    && compaction.keepRecentUserMessages() <= 0) {
                violations.add(new SpecViolation(
                        "compaction.keepRecentUserMessages",
                        "compaction.keepRecentUserMessages 保留的用户消息条数必须为正数: "
                                + compaction.keepRecentUserMessages()));
            }
        }
    }

    private void validateModel(AgentSpec spec, List<SpecViolation> violations) {
        if (spec.model() == null) {
            return;
        }
        ModelSpec model = spec.model();
        if (model.parameters() != null) {
            model.parameters().forEach((key, value) -> {
                if (isBlank(key)) {
                    violations.add(new SpecViolation("model.parameters", "模型参数名称不能为空"));
                }
            });
        }
        if (model.fallbackModel() != null && isBlank(model.fallbackModel().trim())) {
            violations.add(new SpecViolation("model.fallbackModel", "model.fallbackModel 降级模型标识不能为空白"));
        }
        validateSamplingParams(model.samplingParams(), "model.samplingParams", violations);
        if (model.maxIterations() != null && model.maxIterations() <= 0) {
            violations.add(new SpecViolation(
                    "model.maxIterations",
                    "model.maxIterations 最大迭代次数必须为正数: " + model.maxIterations()));
        }
        if (model.executionTimeout() != null && model.executionTimeout() <= 0) {
            violations.add(new SpecViolation(
                    "model.executionTimeout",
                    "model.executionTimeout 执行超时必须为正数: " + model.executionTimeout()));
        }
    }

    private void validateSamplingParams(
            Map<String, Object> samplingParams,
            String field,
            List<SpecViolation> violations) {
        if (samplingParams == null) {
            return;
        }
        samplingParams.forEach((key, value) -> {
            if (isBlank(key)) {
                violations.add(new SpecViolation(field, field + " 采样参数名称不能为空"));
            } else if (!ModelSpec.KNOWN_SAMPLING_PARAMS.contains(key)) {
                violations.add(new SpecViolation(
                        field + "." + key,
                        field + "." + key + " 未知采样参数，允许的取值: "
                                + ModelSpec.KNOWN_SAMPLING_PARAMS));
            }
        });
    }

    private void validateIntegrations(AgentSpec spec, List<SpecViolation> violations) {
        List<IntegrationSpec> integrations = spec.integrations();
        if (integrations == null) {
            // 未声明集成段落时按「无集成」处理，不报错。
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < integrations.size(); index++) {
            IntegrationSpec integration = integrations.get(index);
            String field = "integrations[" + index + "]";
            if (integration == null) {
                violations.add(new SpecViolation(field, "集成声明不能为空"));
                continue;
            }
            if (isBlank(integration.id())) {
                violations.add(new SpecViolation(field + ".id", field + ".id 集成标识不能为空"));
            } else if (!seen.add(integration.id())) {
                violations.add(new SpecViolation(field + ".id", "集成标识重复: " + integration.id()));
            }
            if (isBlank(integration.type())) {
                violations.add(new SpecViolation(field + ".type", field + ".type 集成类型不能为空"));
            }
        }
    }

    private void validateSubAgents(AgentSpec spec, List<SpecViolation> violations) {
        List<SubAgentSpec> subAgents = spec.subAgents();
        if (subAgents == null) {
            // 规格明确要求：未包含子智能体声明时按「无子智能体」处理，不因缺失该段落而拒绝定义。
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < subAgents.size(); index++) {
            SubAgentSpec subAgent = subAgents.get(index);
            String field = "subAgents[" + index + "]";
            if (subAgent == null) {
                violations.add(new SpecViolation(field, "子智能体声明不能为空"));
                continue;
            }
            if (isBlank(subAgent.name())) {
                violations.add(new SpecViolation(field + ".name", field + ".name 子智能体名称不能为空"));
            } else if (!seen.add(subAgent.name())) {
                violations.add(new SpecViolation(field + ".name", "子智能体名称重复: " + subAgent.name()));
            }
            if (isBlank(subAgent.ref())) {
                violations.add(new SpecViolation(
                        field + ".ref",
                        field + ".ref 引用的定义版本不能为空（格式为 名称+版本）"));
            }
            // 权限组字段的合法性 —— 缺失的名称与重复的名称在上面的分支已处理。
            if (isBlank(subAgent.description())) {
                violations.add(new SpecViolation(
                        field + ".description",
                        field + ".description 子智能体职责描述不能为空"));
            }
            if (subAgent.maxIters() != null && subAgent.maxIters() <= 0) {
                violations.add(new SpecViolation(
                        field + ".maxIters",
                        field + ".maxIters 迭代上限必须为正数: " + subAgent.maxIters()));
            }
            // 工具清单中的空白项与重复项 —— 空白项在装配期无法作为工具名使用。
            Set<String> seenTools = new LinkedHashSet<>();
            for (int toolIndex = 0; toolIndex < subAgent.tools().size(); toolIndex++) {
                String toolName = subAgent.tools().get(toolIndex);
                if (isBlank(toolName)) {
                    violations.add(new SpecViolation(
                            field + ".tools[" + toolIndex + "]",
                            field + ".tools[" + toolIndex + "] 工具名不能为空"));
                } else if (!seenTools.add(toolName.trim())) {
                    violations.add(new SpecViolation(
                            field + ".tools[" + toolIndex + "]",
                            "子智能体 " + subAgent.name() + " 的工具清单含重复项: " + toolName));
                }
            }
        }
    }

    private void validateSessionPolicy(AgentSpec spec, List<SpecViolation> violations) {
        SessionPolicy policy = spec.sessionPolicy();
        if (policy == null) {
            // 缺省时使用安全默认值，不报错。
            return;
        }
        if (policy.timeout() != null && policy.timeout() <= 0) {
            violations.add(new SpecViolation(
                    "sessionPolicy.timeout",
                    "sessionPolicy.timeout 会话超时必须为正数: " + policy.timeout()));
        }
        if (policy.maxTurns() != null && policy.maxTurns() <= 0) {
            violations.add(new SpecViolation(
                    "sessionPolicy.maxTurns",
                    "sessionPolicy.maxTurns 最大轮次必须为正数: " + policy.maxTurns()));
        }
        if (policy.historyWindow() != null && policy.historyWindow() < 0) {
            violations.add(new SpecViolation(
                    "sessionPolicy.historyWindow",
                    "sessionPolicy.historyWindow 历史窗口不能为负数: " + policy.historyWindow()));
        }
    }

    private void validateTools(AgentSpec spec, List<SpecViolation> violations) {
        if (spec.tools() == null) {
            return;
        }
        for (int index = 0; index < spec.tools().size(); index++) {
            ToolSpec tool = spec.tools().get(index);
            String field = "tools[" + index + "]";
            if (tool == null) {
                violations.add(new SpecViolation(field, "工具定义不能为空"));
                continue;
            }
            if (isBlank(tool.id())) {
                violations.add(new SpecViolation(field + ".id", "工具标识不能为空"));
            }
            if (isBlank(tool.permissionPolicy())) {
                violations.add(new SpecViolation(field + ".permissionPolicy", field + ".permissionPolicy 权限策略不能为空"));
            } else if (!PERMISSION_POLICIES.contains(tool.permissionPolicy())) {
                violations.add(new SpecViolation(
                        field + ".permissionPolicy",
                        field + ".permissionPolicy 权限策略取值非法: " + tool.permissionPolicy()));
            }
        }
    }

    private void validateCapabilities(AgentSpec spec, List<SpecViolation> violations) {
        if (spec.capabilities() == null) {
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < spec.capabilities().size(); index++) {
            CapabilitySpec capability = spec.capabilities().get(index);
            String field = "capabilities[" + index + "]";
            if (capability == null) {
                violations.add(new SpecViolation(field, "能力定义不能为空"));
                continue;
            }
            if (isBlank(capability.id())) {
                violations.add(new SpecViolation(field + ".id", "能力标识不能为空"));
            } else if (!isKnownCapability(capability.id())) {
                violations.add(new SpecViolation(
                        field + ".id",
                        field + ".id 未知能力标识: " + capability.id()));
            }
            if (!seen.add(capability.id())) {
                violations.add(new SpecViolation(field + ".id", "能力标识重复: " + capability.id()));
            }
            validateCapabilityConfig(capability, field, violations);
        }
    }

    private void validateCapabilityConfig(
            CapabilitySpec capability,
            String field,
            List<SpecViolation> violations) {
        if (capability.config() == null || capability.config().isEmpty()) {
            return;
        }
        List<CapabilityConfigSchema.ConfigKey> allowedKeys =
                CapabilityConfigSchema.allowedKeys(capability.id());
        if (allowedKeys.isEmpty()) {
            return;
        }
        Map<String, CapabilityConfigSchema.ConfigKey> allowedByName = new java.util.HashMap<>();
        allowedKeys.forEach(configKey -> allowedByName.put(configKey.key(), configKey));

        for (Map.Entry<String, Object> entry : capability.config().entrySet()) {
            String key = entry.getKey();
            String keyField = field + ".config." + key;
            if (isBlank(key)) {
                violations.add(new SpecViolation(field + ".config", "能力配置项名称不能为空"));
                continue;
            }
            CapabilityConfigSchema.ConfigKey configKey = allowedByName.get(key);
            if (configKey == null) {
                violations.add(new SpecViolation(
                        keyField,
                        keyField + " 未知配置键，允许的键: " + allowedByName.keySet()));
                continue;
            }
            Object value = entry.getValue();
            if (value == null) {
                violations.add(new SpecViolation(keyField, keyField + " 配置取值不能为空"));
                continue;
            }
            switch (configKey.kind()) {
                case ENUM -> validateEnumValue(configKey, value, keyField, violations);
                case TYPE -> validateTypedValue(configKey, value, keyField, violations);
            }
            // 值域校验前移到 spec 层（R-T4-F5）：
            // schema 的类型系统无法表达「Map 的 value 受枚举约束」，
            // 故逐工具策略的值域由校验器兜住。
            validatePermissionPerTool(capability, key, value, keyField, violations);
            // 记忆能力的数值键同样需要值域兜底（R-T5-4）：
            // schema 只能表达「这是一个 Integer / Double」，
            // 表达不了「topK 必须为正数」「minWeight 必须在 0 到 1 之间」。
            validateMemoryConfigValue(capability, key, value, keyField, violations);
            // 检索与沙箱能力的数值键同样需要值域兜底（Task 5 第 2 批）：
            // 资源上限、注入上限、租约等待时长都必须为正数或非负数，
            // 否则错误会推迟到装配期才暴露，离现场太远。
            validateRagAndSandboxConfigValue(capability, key, value, keyField, violations);
        }
    }

    /**
     * 校验检索与沙箱能力的数值配置键的值域（Task 5 第 2 批）。
     *
     * <p><b>为什么校验器兜住而不是能力自己拦</b>：与记忆能力同理 ——
     * 能力只在被装配时校验，而定义可能在写盘时就带着非法值，
     * 那时错误信息已经远离现场。spec 校验器是定义的入口。
     *
     * @param capability  能力定义
     * @param key         配置键名
     * @param value       配置取值
     * @param keyField    字段路径（用于违规项定位）
     * @param violations  违规项收集器
     */
    private void validateRagAndSandboxConfigValue(
            CapabilitySpec capability,
            String key,
            Object value,
            String keyField,
            List<SpecViolation> violations) {
        String capabilityId = capability.id();
        if ("rag.generic".equals(capabilityId)) {
            validatePositiveInt(key, value, keyField, violations, "topK", "检索条数上限");
            validatePositiveInt(key, value, keyField, violations, "injectLimit", "注入条数上限");
            return;
        }
        if (!"sandbox".equals(capabilityId)) {
            return;
        }
        validatePositiveInt(key, value, keyField, violations, "timeoutSeconds", "执行超时（秒）");
        validatePositiveInt(key, value, keyField, violations, "memoryLimitMb", "内存上限（MB）");
        validatePositiveInt(key, value, keyField, violations, "ephemeralStorageMb", "临时存储上限（MB）");
        if ("leaseWaitSeconds".equals(key) && value instanceof Number number && number.intValue() < 0) {
            violations.add(new SpecViolation(
                    keyField, keyField + " 租约等待时长不能为负数（秒），实际取值: " + number.intValue()));
        }
        if ("cpuLimit".equals(key) && value instanceof Number number) {
            double cpuLimit = number.doubleValue();
            if (cpuLimit <= 0.0d || Double.isNaN(cpuLimit)) {
                violations.add(new SpecViolation(
                        keyField, keyField + " CPU 上限必须为正数，实际取值: " + cpuLimit));
            }
        }
    }

    /**
     * 校验一个必须为正整数的配置键。
     *
     * @param key         配置键名
     * @param value       配置取值
     * @param keyField    字段路径
     * @param violations  违规项收集器
     * @param targetKey   目标键名（与 {@code key} 相同时生效）
     * @param description 取值描述
     */
    private void validatePositiveInt(
            String key,
            Object value,
            String keyField,
            List<SpecViolation> violations,
            String targetKey,
            String description) {
        if (!targetKey.equals(key)) {
            return;
        }
        if (value instanceof Number number && number.intValue() <= 0) {
            violations.add(new SpecViolation(
                    keyField, keyField + " " + description + "必须为正整数，实际取值: " + number.intValue()));
        }
    }

    /**
     * 校验记忆能力的数值配置键的值域（R-T5-4）。
     *
     * <p><b>为什么校验器兜住而不是能力自己拦</b>：能力只在被装配时校验，
     * 而定义可能在<b>写盘时</b>就带着非法值 —— 那时错误信息已经远离现场。
     * spec 校验器是定义的入口，在那里拒绝，错误信息才带得上字段路径。
     * 能力侧仍保留同样的校验（{@code AgentCapability#validate}），
     * 以防绕过 spec 校验器直接装配。
     *
     * @param capability  能力定义
     * @param key         配置键名
     * @param value       配置取值
     * @param keyField    字段路径（用于违规项定位）
     * @param violations  违规项收集器
     */
    private void validateMemoryConfigValue(
            CapabilitySpec capability,
            String key,
            Object value,
            String keyField,
            List<SpecViolation> violations) {
        String capabilityId = capability.id();
        if (!"memory.longterm".equals(capabilityId) && !"memory.episodic".equals(capabilityId)) {
            return;
        }
        if ("topK".equals(key)) {
            if (value instanceof Number number && number.intValue() <= 0) {
                violations.add(new SpecViolation(
                        keyField, keyField + " 召回条数上限必须为正整数，实际取值: " + number.intValue()));
            }
            return;
        }
        if ("halfLifeHours".equals(key)) {
            if (value instanceof Number number && number.intValue() <= 0) {
                violations.add(new SpecViolation(
                        keyField, keyField + " 半衰期必须为正整数（小时），实际取值: " + number.intValue()));
            }
            return;
        }
        if ("minWeight".equals(key)) {
            if (value instanceof Number number) {
                double weight = number.doubleValue();
                if (weight < 0.0d || weight > 1.0d) {
                    violations.add(new SpecViolation(
                            keyField, keyField + " 最小权重必须为 0 到 1 之间的数值，实际取值: " + weight));
                }
            }
        }
    }

    /**
     * 校验 {@code permission.perTool} 的值域（R-T4-F5）。
     *
     * <p>逐工具策略的取值必须落在 {@link CapabilityConfigSchema#PER_TOOL_POLICY_VALUES}
     * 之内；越界时给出<b>合法取值集合</b>。
     * 键（工具名）不得为空白。
     *
     * @param capability  能力定义
     * @param key         配置键名
     * @param value       配置取值
     * @param keyField    字段路径（用于违规项定位）
     * @param violations  违规项收集器
     */
    private void validatePermissionPerTool(
            CapabilitySpec capability,
            String key,
            Object value,
            String keyField,
            List<SpecViolation> violations) {
        if (!"permission".equals(capability.id()) || !"perTool".equals(key)) {
            return;
        }
        if (!(value instanceof Map<?, ?> perTool)) {
            // 类型不合法已由 validateTypedValue 报告，此处不重复。
            return;
        }
        for (Map.Entry<?, ?> entry : perTool.entrySet()) {
            Object toolName = entry.getKey();
            if (toolName == null || String.valueOf(toolName).isBlank()) {
                violations.add(new SpecViolation(
                        keyField, keyField + " 逐工具策略的工具名不能为空"));
                continue;
            }
            Object policy = entry.getValue();
            if (policy == null) {
                violations.add(new SpecViolation(
                        keyField + "." + toolName,
                        keyField + "." + toolName + " 的权限策略取值不能为空，允许的取值: "
                                + CapabilityConfigSchema.PERMISSION_POLICY_VALUES));
                continue;
            }
            String policyText = String.valueOf(policy);
            if (!CapabilityConfigSchema.PER_TOOL_POLICY_VALUES.contains(policyText)) {
                violations.add(new SpecViolation(
                        keyField + "." + toolName,
                        keyField + "." + toolName + " 权限策略取值超出允许集合，允许的取值: "
                                + CapabilityConfigSchema.PERMISSION_POLICY_VALUES
                                + "，实际取值: " + policyText));
            }
        }
    }

    private void validateEnumValue(
            CapabilityConfigSchema.ConfigKey configKey,
            Object value,
            String keyField,
            List<SpecViolation> violations) {
        if (!(value instanceof String text)) {
            violations.add(new SpecViolation(
                    keyField,
                    keyField + " 取值必须是字符串枚举，允许的取值: " + configKey.allowedValues()));
            return;
        }
        if (!configKey.allowedValues().contains(text)) {
            violations.add(new SpecViolation(
                    keyField,
                    keyField + " 取值超出枚举范围，允许的取值: " + configKey.allowedValues() + "，实际取值: " + text));
        }
    }

    private void validateTypedValue(
            CapabilityConfigSchema.ConfigKey configKey,
            Object value,
            String keyField,
            List<SpecViolation> violations) {
        String expectedType = configKey.valueType();
        boolean matched = switch (expectedType) {
            case "java.lang.Integer" -> value instanceof Integer;
            case "java.lang.Long" -> value instanceof Long;
            case "java.lang.Double" -> value instanceof Double;
            case "java.lang.Boolean" -> value instanceof Boolean;
            case "java.lang.String" -> value instanceof String;
            case "java.util.List" -> value instanceof List<?>;
            case "java.util.Map" -> value instanceof Map<?, ?>;
            default -> value != null && value.getClass().getName().equals(expectedType);
        };
        if (!matched) {
            violations.add(new SpecViolation(
                    keyField,
                    keyField + " 取值类型非法，允许的类型: " + expectedType
                            + "，实际类型: " + value.getClass().getName()));
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
