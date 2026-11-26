package io.github.itaudio.agentplatform.spec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SpecValidatorTest {

    /**
     * 契约全表 14 项能力标识的唯一来源是 {@link CapabilityConfigSchema}，
     * 本测试不再自带副本，避免出现互不校验的多份副本。
     */
    private static final Set<String> ALL_CAPABILITY_IDS = CapabilityConfigSchema.CAPABILITY_IDS;

    private final SpecValidator validator = new SpecValidator();

    @Test
    void rejectsUnknownJsonFieldWithFieldNameAndLine() {
        SpecValidationException exception = assertThrows(
                SpecValidationException.class,
                () -> validator.readSpec("{\n  \"apiVersion\": \"v1\",\n  \"kind\": \"Agent\",\n  \"unexpected\": true\n}"));

        assertThat(exception.violations())
                .isNotEmpty()
                .allSatisfy(violation -> {
                    assertThat(violation.message()).contains("unexpected");
                    assertThat(violation.field()).isNotBlank();
                    assertThat(violation.line()).isNotNull().isPositive();
                });
    }

    @Test
    void rejectsMissingModelIdentifier() {
        AgentSpec spec = validSpec();
        AgentSpec withoutModel = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                new ModelSpec(null, spec.model().model(), spec.model().parameters()),
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools());

        List<SpecViolation> violations = validator.validate(withoutModel);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("model.provider");
                    assertThat(violation.message()).contains("model.provider");
                });
    }

    @Test
    void rejectsMissingRequiredMetadata() {
        AgentSpec spec = validSpec();
        AgentSpec withoutMetadata = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                null,
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools());

        List<SpecViolation> violations = validator.validate(withoutMetadata);

        assertThat(violations)
                .extracting(SpecViolation::field)
                .contains("metadata.name", "metadata.version");
        assertThat(violations)
                .extracting(SpecViolation::message)
                .allMatch(message -> message.contains("metadata"));
    }

    @Test
    void rejectsPermissionPolicyOutsideEnum() {
        AgentSpec spec = validSpec();
        AgentSpec invalid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                List.of(new ToolSpec("shell", "EXECUTE_UNRESTRICTED", Map.of())));

        List<SpecViolation> violations = validator.validate(invalid);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("tools[0].permissionPolicy");
                    assertThat(violation.message()).contains("permissionPolicy");
                });
    }

    @Test
    void rejectsInvalidSemanticVersion() {
        AgentSpec spec = validSpec();
        AgentSpec invalid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                new Metadata(spec.metadata().name(), "1.0", spec.metadata().description(), spec.metadata().owner()),
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools());

        List<SpecViolation> violations = validator.validate(invalid);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("metadata.version");
                    assertThat(violation.message()).contains("metadata.version");
                });
    }

    @Test
    void rejectsUnknownCapabilityIdentifier() {
        AgentSpec spec = validSpec();
        AgentSpec invalid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                List.of(new CapabilitySpec("unknown-capability", Map.of())),
                spec.tools());

        List<SpecViolation> violations = validator.validate(invalid);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].id");
                    assertThat(violation.message()).contains("unknown-capability");
                });
    }

    @Test
    void acceptsAllContractCapabilityIdentifiers() {
        List<CapabilitySpec> capabilities = ALL_CAPABILITY_IDS.stream()
                .map(id -> new CapabilitySpec(id, Map.of()))
                .toList();
        AgentSpec spec = new AgentSpec(
                validSpec().apiVersion(),
                validSpec().kind(),
                validSpec().metadata(),
                validSpec().model(),
                validSpec().sysPrompt(),
                capabilities,
                validSpec().tools());

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations).isEmpty();
    }

    @Test
    void acceptsValidCapabilityConfiguration() {
        AgentSpec spec = withCapabilityConfig("memory.longterm", Map.of(
                "topK", 5,
                "halfLifeHours", 24,
                "minWeight", 0.3,
                "store", "PG_VECTOR"));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations).isEmpty();
    }

    @Test
    void rejectsUnknownCapabilityConfigurationKey() {
        AgentSpec spec = withCapabilityConfig("memory.longterm", Map.of(
                "topK", 5,
                "notAllowedKey", "value"));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].config.notAllowedKey");
                    assertThat(violation.message()).contains("notAllowedKey");
                });
    }

    @Test
    void tracingCapabilityAcceptsTheEnabledSwitchKey() {
        // Minor-3：配置键由 sampleRatio 改名为 enabled ——
        // 框架的追踪中间件只有无参构造器，平台无法传递真正的采样率，
        // 故 enabled 当前仅区分 0 与非 0。
        AgentSpec spec = withCapabilityConfig("tracing", Map.of(
                "exporter", "OTLP",
                "enabled", 0.5d));

        assertThat(validator.validate(spec))
                .as("enabled 是 tracing 能力的合法配置键")
                .isEmpty();
    }

    @Test
    void legacySampleRatioKeyIsNoLongerAccepted() {
        // Minor-3：旧键名 sampleRatio 已改名 —— 它名不副实，
        // 留着只会让人以为平台支持比例采样。
        // 契约表已移除该键，校验层必须把它判为未知配置键。
        AgentSpec spec = withCapabilityConfig("tracing", Map.of("sampleRatio", 0.5d));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .as("旧键名 sampleRatio 已从契约表移除，spec 校验必须拒绝它")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].config.sampleRatio");
                    assertThat(violation.message()).contains("sampleRatio");
                });
    }

    @Test
    void permissionTimeoutSecondsKeyIsNoLongerAccepted() {
        // Important D：permission.timeoutSeconds 登记在 schema 却从未被读取 ——
        // 用户写下它，校验通过、装配成功、审批行为完全不变、系统不吭声。
        //
        // 裁决是**摘除**（不接线）：框架权限包
        // （io.agentscope.core.permission.*：PermissionEngine /
        // PermissionContextState / PermissionDecision / PermissionRule /
        // PermissionMode）完全没有 timeout / Duration 概念，
        // spec 侧的权限要求也只有「始终允许 / 始终询问 / 拒绝」三态，
        // SPI 权限契约里也没有超时参数 ——
        // 硬接线只能引入一层平台无法真正兑现的语义。
        //
        // 与 tracing.sampleRatio 同理：键名不副实的键不提供。
        // 契约表已移除该键，校验层必须把它判为未知配置键。
        AgentSpec spec = withCapabilityConfig("permission", Map.of("timeoutSeconds", 30));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .as("permission.timeoutSeconds 已从契约表移除（框架无审批超时钩子），"
                        + "spec 校验必须拒绝它 —— 不能让它静默通过却不生效")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].config.timeoutSeconds");
                    assertThat(violation.message()).contains("timeoutSeconds");
                });
    }

    @Test
    void rejectsCapabilityConfigurationValueOutsideEnum() {
        AgentSpec spec = withCapabilityConfig("memory.longterm", Map.of(
                "store", "NOT_A_VALID_STORE"));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].config.store");
                    assertThat(violation.message()).contains("NOT_A_VALID_STORE");
                });
    }

    @Test
    void rejectsCapabilityConfigurationValueWithWrongType() {
        AgentSpec spec = withCapabilityConfig("memory.longterm", Map.of(
                "topK", "not-a-number"));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].config.topK");
                    assertThat(violation.message()).contains("topK");
                });
    }

    @Test
    void capabilitySchemaCoversExactlyFourteenContractCapabilityIds() {
        // 注意：本断言的两侧同源于 SCHEMA.keySet()，因此是**恒真**的，
        // 只能校验契约全表规模为 14，不具备防漂移作用。
        // 真正守护「文档 / 实现不漂移」的是 ReadmeConsistencyTest
        // —— 它从 README.md 抽取能力标识清单并与实现比对。
        Set<String> capabilityIds = CapabilityConfigSchema.capabilityIds();

        assertThat(capabilityIds).hasSize(14);
        assertThat(capabilityIds).containsExactlyInAnyOrderElementsOf(ALL_CAPABILITY_IDS);
    }

    @Test
    void rejectsCapabilityIdentifierMissingFromContractTable() {
        // 模拟"从契约全表移除某项"：构造一个剔除了某项的自定义能力集，
        // 校验器必须拒绝该能力标识 —— 证明能力标识判定确实基于单一来源。
        String removed = "memory.shortterm";
        Set<String> reduced = ALL_CAPABILITY_IDS.stream()
                .filter(id -> !id.equals(removed))
                .collect(java.util.stream.Collectors.toSet());
        SpecValidator reducedValidator = new SpecValidator(reduced);

        AgentSpec spec = withCapabilityConfig(removed, Map.of());
        List<SpecViolation> violations = reducedValidator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("capabilities[0].id");
                    assertThat(violation.message()).contains(removed);
                });
    }

    @Test
    void defaultValidatorUsesContractCapabilityTable() {
        // 默认构造器必须以 CapabilityConfigSchema.CAPABILITY_IDS 为唯一依据。
        SpecValidator defaultValidator = new SpecValidator();
        List<CapabilitySpec> capabilities = ALL_CAPABILITY_IDS.stream()
                .map(id -> new CapabilitySpec(id, Map.of()))
                .toList();
        AgentSpec spec = new AgentSpec(
                validSpec().apiVersion(),
                validSpec().kind(),
                validSpec().metadata(),
                validSpec().model(),
                validSpec().sysPrompt(),
                capabilities,
                validSpec().tools());

        assertThat(defaultValidator.validate(spec)).isEmpty();
    }

    @Test
    void reportsSingleViolationWhenModelIsAbsent() {
        AgentSpec spec = validSpec();
        AgentSpec withoutModel = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                null,
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools());

        List<SpecViolation> violations = validator.validate(withoutModel);

        assertThat(violations)
                .filteredOn(violation -> violation.field().startsWith("model"))
                .hasSize(1);
        assertThat(violations)
                .anySatisfy(violation -> assertThat(violation.field()).isEqualTo("model"));
    }

    @Test
    void acceptsValidDefinition() {
        List<SpecViolation> violations = validator.validate(validSpec());

        assertThat(violations).isEmpty();
    }

    @Test
    void acceptsDefinitionWithAllDeclarationSections() {
        AgentSpec spec = new AgentSpec(
                "v1",
                "Agent",
                new Metadata("full-agent", "1.0.0", "完整声明的智能体", "platform-team"),
                new ModelSpec(
                        "openai",
                        "gpt-4.1",
                        Map.of("temperature", 0.2),
                        "gpt-4.1-mini",
                        Map.of("temperature", 0.2, "topP", 0.9, "maxTokens", 4096),
                        10,
                        60_000L),
                "你是一名助手",
                List.of(new CapabilitySpec("memory.shortterm", Map.of("maxMessages", 20))),
                List.of(new ToolSpec("knowledge-search", "ALLOW", Map.of())),
                List.of(
                        new IntegrationSpec("mcp-primary", "mcp", "https://mcp.example.com", true,
                                Map.of("transport", "SSE")),
                        new IntegrationSpec("mcp-secondary", "mcp", "https://mcp2.example.com", false,
                                Map.of())),
                List.of(new SubAgentSpec(
                        "researcher",
                        "负责资料检索的子智能体",
                        "research-agent@1.2.0",
                        List.of("rag.generic"))),
                new SessionPolicy(300_000L, 20, 10, false));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations).isEmpty();
    }

    @Test
    void treatsMissingSubAgentSectionAsNoSubAgents() {
        // 规格：定义未包含子智能体声明时按「无子智能体」处理，不因缺失该段落而拒绝定义。
        AgentSpec spec = new AgentSpec(
                validSpec().apiVersion(),
                validSpec().kind(),
                validSpec().metadata(),
                validSpec().model(),
                validSpec().sysPrompt(),
                validSpec().capabilities(),
                validSpec().tools());

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations).isEmpty();
        assertThat(spec.subAgents()).isEmpty();
    }

    @Test
    void treatsMissingIntegrationSectionAsNoIntegrations() {
        AgentSpec spec = new AgentSpec(
                validSpec().apiVersion(),
                validSpec().kind(),
                validSpec().metadata(),
                validSpec().model(),
                validSpec().sysPrompt(),
                validSpec().capabilities(),
                validSpec().tools());

        assertThat(spec.integrations()).isEmpty();
        assertThat(validator.validate(spec)).isEmpty();
    }

    @Test
    void appliesSafeDefaultSessionPolicyWhenAbsent() {
        AgentSpec spec = new AgentSpec(
                validSpec().apiVersion(),
                validSpec().kind(),
                validSpec().metadata(),
                validSpec().model(),
                validSpec().sysPrompt(),
                validSpec().capabilities(),
                validSpec().tools());

        assertThat(spec.sessionPolicy()).isNotNull();
        assertThat(spec.sessionPolicy().timeout()).isEqualTo(SessionPolicy.DEFAULT_TIMEOUT);
        assertThat(spec.sessionPolicy().maxTurns()).isEqualTo(SessionPolicy.DEFAULT_MAX_TURNS);
        assertThat(spec.sessionPolicy().historyWindow()).isEqualTo(SessionPolicy.DEFAULT_HISTORY_WINDOW);
        assertThat(spec.sessionPolicy().persistent()).isEqualTo(SessionPolicy.DEFAULT_PERSISTENT);
    }

    @Test
    void rejectsDuplicateIntegrationIdentifier() {
        AgentSpec spec = withIntegrations(
                new IntegrationSpec("mcp-primary", "mcp", "https://a.example.com", true, Map.of()),
                new IntegrationSpec("mcp-primary", "mcp", "https://b.example.com", true, Map.of()));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("integrations[1].id");
                    assertThat(violation.message()).contains("mcp-primary");
                });
    }

    @Test
    void rejectsDuplicateSubAgentName() {
        AgentSpec spec = withSubAgents(
                new SubAgentSpec("researcher", "第一个", "a@1.0.0", List.of()),
                new SubAgentSpec("researcher", "第二个", "b@1.0.0", List.of()));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("subAgents[1].name");
                    assertThat(violation.message()).contains("researcher");
                });
    }

    @Test
    void rejectsEmptySubAgentName() {
        AgentSpec spec = withSubAgents(new SubAgentSpec("  ", "描述", "a@1.0.0", List.of()));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("subAgents[0].name");
                    assertThat(violation.message()).contains("subAgents[0].name");
                });
    }

    @Test
    void rejectsNonPositiveMaxIterations() {
        AgentSpec spec = withModel(new ModelSpec(
                "openai", "gpt-4.1", Map.of(), null, Map.of(), -1, null));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("model.maxIterations");
                    assertThat(violation.message()).contains("model.maxIterations");
                });
    }

    @Test
    void rejectsNonPositiveExecutionTimeout() {
        AgentSpec spec = withModel(new ModelSpec(
                "openai", "gpt-4.1", Map.of(), null, Map.of(), null, 0L));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("model.executionTimeout");
                    assertThat(violation.message()).contains("model.executionTimeout");
                });
    }

    @Test
    void rejectsUnknownSamplingParameterKey() {
        AgentSpec spec = withModel(new ModelSpec(
                "openai", "gpt-4.1", Map.of(), null, Map.of("notAParam", 1), null, null));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("model.samplingParams.notAParam");
                    assertThat(violation.message()).contains("notAParam");
                });
    }

    @Test
    void rejectsBlankFallbackModel() {
        AgentSpec spec = withModel(new ModelSpec(
                "openai", "gpt-4.1", Map.of(), "   ", Map.of(), null, null));

        List<SpecViolation> violations = validator.validate(spec);

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).isEqualTo("model.fallbackModel");
                    assertThat(violation.message()).contains("model.fallbackModel");
                });
    }

    @Test
    void acceptsKnownSamplingParameters() {
        AgentSpec spec = withModel(new ModelSpec(
                "openai", "gpt-4.1", Map.of(),
                "gpt-4.1-mini",
                Map.of("temperature", 0.2, "topP", 0.9, "maxTokens", 4096),
                10,
                60_000L));

        assertThat(validator.validate(spec)).isEmpty();
    }

    @Test
    void readsFullDefinitionFromJsonIncludingNewSections() throws SpecValidationException {
        String json = """
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "full-agent", "version": "1.0.0", "description": "完整声明", "owner": "team"},
                  "model": {
                    "provider": "openai",
                    "model": "gpt-4.1",
                    "parameters": {"temperature": 0.2},
                    "fallbackModel": "gpt-4.1-mini",
                    "samplingParams": {"topP": 0.9},
                    "maxIterations": 10,
                    "executionTimeout": 60000
                  },
                  "sysPrompt": "你是一名助手",
                  "capabilities": [{"id": "memory.shortterm", "config": {"maxMessages": 20}}],
                  "tools": [{"id": "search", "permissionPolicy": "ALLOW"}],
                  "integrations": [
                    {"id": "mcp-primary", "type": "mcp", "endpoint": "https://x.example.com",
                     "enabled": true, "config": {"transport": "SSE"}}
                  ],
                  "subAgents": [
                    {"name": "researcher", "description": "检索子智能体", "ref": "research@1.0.0",
                     "capabilities": ["rag.generic"]}
                  ],
                  "sessionPolicy": {"timeout": 300000, "maxTurns": 20, "historyWindow": 10, "persistent": false}
                }
                """;

        AgentSpec spec = validator.readSpec(json);

        assertThat(spec.integrations()).hasSize(1);
        assertThat(spec.integrations().get(0).id()).isEqualTo("mcp-primary");
        assertThat(spec.integrations().get(0).type()).isEqualTo("mcp");
        assertThat(spec.integrations().get(0).enabled()).isTrue();
        assertThat(spec.subAgents()).hasSize(1);
        assertThat(spec.subAgents().get(0).name()).isEqualTo("researcher");
        assertThat(spec.subAgents().get(0).ref()).isEqualTo("research@1.0.0");
        assertThat(spec.subAgents().get(0).capabilities()).containsExactly("rag.generic");
        assertThat(spec.sessionPolicy().maxTurns()).isEqualTo(20);
        assertThat(spec.model().fallbackModel()).isEqualTo("gpt-4.1-mini");
        assertThat(spec.model().samplingParams()).containsEntry("topP", 0.9);
        assertThat(spec.model().maxIterations()).isEqualTo(10);
        assertThat(spec.model().executionTimeout()).isEqualTo(60_000L);
        assertThat(validator.validate(spec)).isEmpty();
    }

    @Test
    void readsDefinitionWithoutOptionalSectionsAndFillsDefaults() throws SpecValidationException {
        String json = """
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "minimal", "version": "1.0.0"},
                  "model": {"provider": "openai", "model": "gpt-4.1"},
                  "sysPrompt": "你是一名助手"
                }
                """;

        AgentSpec spec = validator.readSpec(json);

        assertThat(spec.integrations()).isEmpty();
        assertThat(spec.subAgents()).isEmpty();
        assertThat(spec.sessionPolicy()).isNotNull();
        assertThat(spec.sessionPolicy().timeout()).isEqualTo(SessionPolicy.DEFAULT_TIMEOUT);
        assertThat(spec.capabilities()).isEmpty();
        assertThat(spec.tools()).isEmpty();
        assertThat(validator.validate(spec)).isEmpty();
    }

    private static AgentSpec withCapabilityConfig(String capabilityId, Map<String, Object> config) {
        AgentSpec spec = validSpec();
        return new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                List.of(new CapabilitySpec(capabilityId, config)),
                spec.tools());
    }

    private static AgentSpec withIntegrations(IntegrationSpec... integrations) {
        AgentSpec spec = validSpec();
        return new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools(),
                List.of(integrations),
                List.of(),
                SessionPolicy.defaults());
    }

    private static AgentSpec withSubAgents(SubAgentSpec... subAgents) {
        AgentSpec spec = validSpec();
        return new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools(),
                List.of(),
                List.of(subAgents),
                SessionPolicy.defaults());
    }

    private static AgentSpec withModel(ModelSpec model) {
        AgentSpec spec = validSpec();
        return new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                model,
                spec.sysPrompt(),
                spec.capabilities(),
                spec.tools());
    }

    private static AgentSpec validSpec() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("customer-service", "1.0.0", "客户服务智能体", "platform-team"),
                new ModelSpec("openai", "gpt-4.1", Map.of("temperature", 0.2)),
                "你是一名客户服务助手",
                List.of(new CapabilitySpec("memory.shortterm", Map.of("maxMessages", 20))),
                List.of(new ToolSpec("knowledge-search", "ALLOW", Map.of())));
    }

    // ---- 逐工具策略的值域校验（R-T4-F5）------------------------------------------------

    @Test
    void rejectsPerToolPolicyOutsideTheAllowedValueSet() {
        AgentSpec spec = validSpec();
        AgentSpec invalid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                List.of(new CapabilitySpec(
                        "permission",
                        Map.of(
                                "defaultPolicy", "ALLOW",
                                "perTool", Map.of("rm_rf", "ASK")))),
                spec.tools());

        List<SpecViolation> violations = validator.validate(invalid);

        assertThat(violations)
                .as("逐工具策略的值域必须在 spec 层被拒绝，不能推迟到装配期")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("perTool");
                    assertThat(violation.message()).contains("允许的取值");
                    assertThat(violation.message())
                            .contains("ALLOW")
                            .contains("DENY")
                            .contains("REQUIRE_APPROVAL");
                });
    }

    @Test
    void acceptsPerToolPoliciesWithinTheAllowedValueSet() {
        AgentSpec spec = validSpec();
        AgentSpec valid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                List.of(new CapabilitySpec(
                        "permission",
                        Map.of(
                                "defaultPolicy", "REQUIRE_APPROVAL",
                                "perTool", Map.of(
                                        "a", "ALLOW",
                                        "b", "DENY",
                                        "c", "REQUIRE_APPROVAL")))),
                spec.tools());

        List<SpecViolation> violations = validator.validate(valid);

        assertThat(violations)
                .as("合法取值不应产生违规项")
                .noneSatisfy(violation -> violation.field().contains("perTool"));
    }

    @Test
    void rejectsPerToolPolicyWithBlankToolName() {
        AgentSpec spec = validSpec();
        AgentSpec invalid = new AgentSpec(
                spec.apiVersion(),
                spec.kind(),
                spec.metadata(),
                spec.model(),
                spec.sysPrompt(),
                List.of(new CapabilitySpec(
                        "permission",
                        Map.of("perTool", Map.of("  ", "ALLOW")))),
                spec.tools());

        List<SpecViolation> violations = validator.validate(invalid);

        assertThat(violations)
                .anySatisfy(violation -> violation.message().contains("工具名不能为空"));
    }

    @Test
    void perToolPolicyValueSetIsSharedWithTheDefaultPolicyVocabulary() {
        assertThat(CapabilityConfigSchema.PER_TOOL_POLICY_VALUES)
                .containsExactlyInAnyOrder("ALLOW", "DENY", "REQUIRE_APPROVAL");
    }

    // ---- 记忆能力的数值值域校验（R-T5-4）----------------------------------------------

    @Test
    void rejectsNonPositiveTopKForLongTermMemory() {
        List<SpecViolation> violations =
                validator.validate(withCapabilityConfig("memory.longterm", Map.of("topK", 0)));

        assertThat(violations)
                .as("topK 的值域必须在 spec 层被拒绝，不能推迟到装配期")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("topK");
                    assertThat(violation.message()).contains("正整数");
                });
    }

    @Test
    void rejectsNonPositiveHalfLifeHoursForEpisodicMemory() {
        List<SpecViolation> violations =
                validator.validate(withCapabilityConfig("memory.episodic", Map.of("halfLifeHours", -1)));

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("halfLifeHours");
                    assertThat(violation.message()).contains("正整数");
                });
    }

    @Test
    void rejectsMinWeightOutsideTheUnitInterval() {
        List<SpecViolation> tooHigh =
                validator.validate(withCapabilityConfig("memory.episodic", Map.of("minWeight", 1.5d)));
        List<SpecViolation> tooLow =
                validator.validate(withCapabilityConfig("memory.longterm", Map.of("minWeight", -0.1d)));

        assertThat(tooHigh)
                .as("minWeight 必须落在 0 到 1 之间")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("minWeight");
                    assertThat(violation.message()).contains("0 到 1");
                });
        assertThat(tooLow)
                .anySatisfy(violation -> violation.field().contains("minWeight"));
    }

    @Test
    void acceptsValidMemoryConfiguration() {
        assertThat(validator.validate(withCapabilityConfig(
                        "memory.longterm", Map.of("topK", 5, "minWeight", 0.1d, "store", "PG_VECTOR"))))
                .as("合法的记忆配置不得被误拒")
                .isEmpty();
        assertThat(validator.validate(withCapabilityConfig(
                        "memory.episodic", Map.of("topK", 10, "halfLifeHours", 24, "store", "MEM0"))))
                .isEmpty();
    }

    // ---- 检索与沙箱能力的值域校验（Task 5 第 2 批）-----------------------------------

    @Test
    void rejectsNonPositiveInjectLimitForRag() {
        List<SpecViolation> violations =
                validator.validate(withCapabilityConfig("rag.generic", Map.of("injectLimit", 0)));

        assertThat(violations)
                .as("注入上限的值域必须在 spec 层被拒绝，不能推迟到装配期")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("injectLimit");
                    assertThat(violation.message()).contains("正整数");
                });
    }

    @Test
    void rejectsNonPositiveResourceLimitsForSandbox() {
        assertThat(validator.validate(withCapabilityConfig("sandbox", Map.of("timeoutSeconds", 0))))
                .anySatisfy(violation -> violation.field().contains("timeoutSeconds"));
        assertThat(validator.validate(withCapabilityConfig("sandbox", Map.of("memoryLimitMb", 0))))
                .anySatisfy(violation -> violation.field().contains("memoryLimitMb"));
        assertThat(validator.validate(withCapabilityConfig("sandbox", Map.of("ephemeralStorageMb", 0))))
                .anySatisfy(violation -> violation.field().contains("ephemeralStorageMb"));
        assertThat(validator.validate(withCapabilityConfig("sandbox", Map.of("cpuLimit", 0.0d))))
                .anySatisfy(violation -> violation.field().contains("cpuLimit"));
    }

    @Test
    void rejectsNegativeLeaseWaitSecondsForSandbox() {
        List<SpecViolation> violations =
                validator.validate(withCapabilityConfig("sandbox", Map.of("leaseWaitSeconds", -1)));

        assertThat(violations)
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("leaseWaitSeconds");
                    assertThat(violation.message()).contains("负数");
                });
    }

    @Test
    void rejectsUnknownLeaseWaitPolicyForSandbox() {
        List<SpecViolation> violations =
                validator.validate(withCapabilityConfig("sandbox", Map.of("leaseWaitPolicy", "MAGIC")));

        assertThat(violations)
                .as("租约等待策略的取值必须被枚举约束")
                .anySatisfy(violation -> {
                    assertThat(violation.field()).contains("leaseWaitPolicy");
                    assertThat(violation.message()).contains("允许的取值");
                });
    }

    @Test
    void acceptsBothBuiltinRagProviders() {
        assertThat(validator.validate(withCapabilityConfig(
                        "rag.generic", Map.of("provider", "http-retrieval"))))
                .as("内置的两种检索后端都必须是合法取值")
                .isEmpty();
        assertThat(validator.validate(withCapabilityConfig(
                        "rag.generic", Map.of("provider", "local-lexical"))))
                .isEmpty();
    }

    @Test
    void acceptsValidSandboxConfiguration() {
        assertThat(validator.validate(withCapabilityConfig("sandbox", Map.of(
                        "timeoutSeconds", 60,
                        "cpuLimit", 2.0d,
                        "memoryLimitMb", 1024,
                        "ephemeralStorageMb", 2048,
                        "leaseWaitPolicy", "WAIT",
                        "leaseWaitSeconds", 5,
                        "imageWhitelist", List.of("app:1.0"),
                        "artifactTargets", List.of("/artifacts")))))
                .as("合法的沙箱配置不得被误拒")
                .isEmpty();
    }

    @Test
    void sandboxConfigSchemaCarriesNoBackendIdentifier() {
        // 5.12：后端由部署配置决定，SHALL NOT 硬编码进智能体定义。
        for (CapabilityConfigSchema.ConfigKey configKey :
                CapabilityConfigSchema.allowedKeys("sandbox")) {
            assertThat(configKey.key().toLowerCase(java.util.Locale.ROOT))
                    .as("sandbox 的配置键不得出现具体后端标识: " + configKey.key())
                    .doesNotContain("docker", "kubernetes", "kubectl", "backend");
            if (configKey.kind() == CapabilityConfigSchema.ValueKind.ENUM) {
                assertThat(configKey.allowedValues())
                        .as("sandbox 的枚举取值不得出现具体后端标识: " + configKey.key())
                        .doesNotContain("docker", "kubernetes", "kubectl", "container", "backend");
            }
        }
    }
}
