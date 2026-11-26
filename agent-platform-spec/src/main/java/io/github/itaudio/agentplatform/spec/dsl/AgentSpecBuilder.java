package io.github.itaudio.agentplatform.spec.dsl;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.CompactionSpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.SubAgentSpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import io.github.itaudio.agentplatform.spec.WorkspaceSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 代码式智能体定义构造器。
 *
 * <p><b>与 YAML 解析产出同构</b>：本构造器产出的 {@link AgentSpec}
 * 与 {@code AgentSpecParser} 产出的 {@link AgentSpec}
 * 是<b>同一个类型</b>、承载<b>同一个</b> {@link CapabilitySpec} 结构 ——
 * 因此「声明式 + 代码式」的混合装配只需把两者合并成<b>一份</b>定义，
 * 再走<b>同一条</b>装配路径，不存在第二条装配通路。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class AgentSpecBuilder {

    /** 身份元数据。 */
    private Metadata metadata = new Metadata("", "", "", "");

    /** 模型配置。 */
    private ModelSpec model = new ModelSpec("", "", Map.of());

    /** 基础系统提示词。 */
    private String sysPrompt;

    /** 能力声明。 */
    private final List<CapabilitySpec> capabilities = new ArrayList<>();

    /** 工具声明。 */
    private final List<ToolSpec> tools = new ArrayList<>();

    /** 集成声明。 */
    private final List<IntegrationSpec> integrations = new ArrayList<>();

    /** 子智能体声明。 */
    private final List<SubAgentSpec> subAgents = new ArrayList<>();

    /** 会话策略。 */
    private SessionPolicy sessionPolicy = SessionPolicy.defaults();

    /** 工作区声明。 */
    private WorkspaceSpec workspace;

    /** 上下文压缩策略。 */
    private CompactionSpec compaction;

    /**
     * 构造一个空构造器。
     */
    public AgentSpecBuilder() {
    }

    /**
     * 设置身份元数据。
     *
     * @param name        名称
     * @param version     版本（语义化版本格式）
     * @param description 描述
     * @param owner       负责人
     * @return 当前构造器
     */
    public AgentSpecBuilder metadata(String name, String version, String description, String owner) {
        this.metadata = new Metadata(name, version, description, owner);
        return this;
    }

    /**
     * 设置模型标识与供应商标识。
     *
     * @param provider 模型供应商标识
     * @param model    模型标识
     * @return 当前构造器
     */
    public AgentSpecBuilder model(String provider, String model) {
        this.model = new ModelSpec(provider, model, Map.of());
        return this;
    }

    /**
     * 设置模型标识（供应商标识缺省为 {@code default}）。
     *
     * @param model 模型标识
     * @return 当前构造器
     */
    public AgentSpecBuilder model(String model) {
        return model("default", model);
    }

    /**
     * 设置采样参数。
     *
     * @param parameters 采样参数
     * @return 当前构造器
     */
    public AgentSpecBuilder parameters(Map<String, Object> parameters) {
        this.model = new ModelSpec(
                model.provider(),
                model.model(),
                parameters == null ? Map.of() : parameters,
                model.fallbackModel(),
                model.samplingParams(),
                model.maxIterations(),
                model.executionTimeout());
        return this;
    }

    /**
     * 设置最大迭代次数。
     *
     * @param maxIterations 最大迭代次数
     * @return 当前构造器
     */
    public AgentSpecBuilder maxIterations(Integer maxIterations) {
        this.model = new ModelSpec(
                model.provider(),
                model.model(),
                model.parameters(),
                model.fallbackModel(),
                model.samplingParams(),
                maxIterations,
                model.executionTimeout());
        return this;
    }

    /**
     * 设置执行超时（毫秒）。
     *
     * @param executionTimeout 执行超时
     * @return 当前构造器
     */
    public AgentSpecBuilder executionTimeout(Long executionTimeout) {
        this.model = new ModelSpec(
                model.provider(),
                model.model(),
                model.parameters(),
                model.fallbackModel(),
                model.samplingParams(),
                model.maxIterations(),
                executionTimeout);
        return this;
    }

    /**
     * 设置基础系统提示词。
     *
     * @param sysPrompt 基础系统提示词
     * @return 当前构造器
     */
    public AgentSpecBuilder sysPrompt(String sysPrompt) {
        this.sysPrompt = sysPrompt;
        return this;
    }

    /**
     * 声明一项能力。
     *
     * @param id    能力标识
     * @param config 该能力的配置项
     * @return 当前构造器
     */
    public AgentSpecBuilder capability(String id, Map<String, Object> config) {
        capabilities.add(new CapabilitySpec(id, config == null ? Map.of() : config));
        return this;
    }

    /**
     * 声明一项能力（无配置）。
     *
     * @param id 能力标识
     * @return 当前构造器
     */
    public AgentSpecBuilder capability(String id) {
        return capability(id, Map.of());
    }

    /**
     * 声明一项能力并配置其配置项。
     *
     * @param id       能力标识
     * @param configurer 配置动作；收到的对象是「配置项 Map 的可变视图」
     * @return 当前构造器
     */
    public AgentSpecBuilder capability(String id, Consumer<Map<String, Object>> configurer) {
        Map<String, Object> config = new LinkedHashMap<>();
        if (configurer != null) {
            configurer.accept(config);
        }
        return capability(id, config);
    }

    /**
     * 声明一项工具。
     *
     * @param id               工具标识
     * @param permissionPolicy 权限策略（{@code ALLOW} / {@code DENY} / {@code REQUIRE_APPROVAL}）
     * @param config           工具配置
     * @return 当前构造器
     */
    public AgentSpecBuilder tool(String id, String permissionPolicy, Map<String, Object> config) {
        tools.add(new ToolSpec(id, permissionPolicy, config == null ? Map.of() : config));
        return this;
    }

    /**
     * 声明一项工具（无差异化配置）。
     *
     * @param id               工具标识
     * @param permissionPolicy 权限策略
     * @return 当前构造器
     */
    public AgentSpecBuilder tool(String id, String permissionPolicy) {
        return tool(id, permissionPolicy, Map.of());
    }

    /**
     * 声明一项外部集成。
     *
     * @param id       集成标识
     * @param type     集成类型
     * @param endpoint 端点地址
     * @param config   差异化配置
     * @return 当前构造器
     */
    public AgentSpecBuilder integration(String id, String type, String endpoint, Map<String, Object> config) {
        integrations.add(new IntegrationSpec(id, type, endpoint, Boolean.TRUE, config == null ? Map.of() : config));
        return this;
    }

    /**
     * 声明一项子智能体。
     *
     * @param name         子智能体名称
     * @param description  描述
     * @param ref          引用的定义版本（{@code 名称@版本}）
     * @param capabilities 额外启用的能力
     * @return 当前构造器
     */
    public AgentSpecBuilder subAgent(
            String name, String description, String ref, List<String> capabilities) {
        subAgents.add(new SubAgentSpec(name, description, ref, capabilities == null ? List.of() : capabilities));
        return this;
    }

    /**
     * 设置会话策略。
     *
     * @param sessionPolicy 会话策略
     * @return 当前构造器
     */
    public AgentSpecBuilder sessionPolicy(SessionPolicy sessionPolicy) {
        this.sessionPolicy = sessionPolicy == null ? SessionPolicy.defaults() : sessionPolicy;
        return this;
    }

    /**
     * 设置工作区声明。
     *
     * @param workspace 工作区声明
     * @return 当前构造器
     */
    public AgentSpecBuilder workspace(WorkspaceSpec workspace) {
        this.workspace = workspace;
        return this;
    }

    /**
     * 设置上下文压缩策略。
     *
     * @param compaction 上下文压缩策略
     * @return 当前构造器
     */
    public AgentSpecBuilder compaction(CompactionSpec compaction) {
        this.compaction = compaction;
        return this;
    }

    /**
     * 产出智能体定义。
     *
     * @return 智能体定义
     */
    public AgentSpec build() {
        return new AgentSpec(
                "v1",
                "Agent",
                metadata,
                model,
                sysPrompt,
                List.copyOf(capabilities),
                List.copyOf(tools),
                List.copyOf(integrations),
                List.copyOf(subAgents),
                sessionPolicy,
                workspace,
                compaction);
    }
}