package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 智能体声明。
 *
 * <p>覆盖规格要求的全部声明段落：身份元数据、模型配置、基础系统提示词、
 * 能力声明集合、工具声明集合、外部集成服务器声明、子智能体声明与会话策略。
 *
 * <p><b>工作区与上下文压缩策略</b>：{@link WorkspaceSpec} 与
 * {@link CompactionSpec} 是<b>可选</b>段落 ——
 * 它们的存在是为了让「既有 Markdown + YAML 前置元数据格式」转换过来时
 * <b>工作区模式</b>与<b>上下文压缩策略</b>能够被保留（互操作要求语义等价）。
 * 未声明时为 {@code null}，表示「未声明」而不是「取了个缺省值」——
 * 缺省值与「未声明」是<b>两件事</b>。
 *
 * <p>可选段落缺省合法：未包含集成或子智能体声明时按「无集成 / 无子智能体」处理，
 * 不因缺失该段落而拒绝定义；会话策略缺省时取 {@link SessionPolicy#defaults()}。
 */
public record AgentSpec(
        String apiVersion,
        String kind,
        Metadata metadata,
        ModelSpec model,
        String sysPrompt,
        List<CapabilitySpec> capabilities,
        List<ToolSpec> tools,
        @JsonProperty("integrations") List<IntegrationSpec> integrations,
        @JsonProperty("subAgents") List<SubAgentSpec> subAgents,
        @JsonProperty("sessionPolicy") SessionPolicy sessionPolicy,
        @JsonProperty("workspace") WorkspaceSpec workspace,
        @JsonProperty("compaction") CompactionSpec compaction) {

    /**
     * 规范化构造：可选段落缺省时补齐安全缺省值，
     * 保证 null 不会出现在本该非空的字段上（集成 / 子智能体视为空列表，
     * 会话策略取 {@link SessionPolicy#defaults()}）。
     */
    @JsonCreator
    public AgentSpec {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        tools = tools == null ? List.of() : List.copyOf(tools);
        integrations = integrations == null ? List.of() : List.copyOf(integrations);
        subAgents = subAgents == null ? List.of() : List.copyOf(subAgents);
        sessionPolicy = sessionPolicy == null ? SessionPolicy.defaults() : sessionPolicy;
    }

    /**
     * 缺省构造：未提供集成、子智能体与会话策略时取安全缺省值。
     *
     * @param apiVersion 定义格式版本
     * @param kind 定义种类
     * @param metadata 身份元数据
     * @param model 模型配置
     * @param sysPrompt 基础系统提示词
     * @param capabilities 能力声明集合
     * @param tools 工具声明集合
     */
    public AgentSpec(
            String apiVersion,
            String kind,
            Metadata metadata,
            ModelSpec model,
            String sysPrompt,
            List<CapabilitySpec> capabilities,
            List<ToolSpec> tools) {
        this(apiVersion, kind, metadata, model, sysPrompt, capabilities, tools,
                List.of(), List.of(), SessionPolicy.defaults(), null, null);
    }

    /**
     * 兼容十字段构造方式（未声明工作区与上下文压缩策略）。
     *
     * @param apiVersion   定义格式版本
     * @param kind         定义种类
     * @param metadata     身份元数据
     * @param model        模型配置
     * @param sysPrompt    基础系统提示词
     * @param capabilities 能力声明集合
     * @param tools        工具声明集合
     * @param integrations 外部集成服务器声明
     * @param subAgents    子智能体声明
     * @param sessionPolicy 会话策略
     */
    public AgentSpec(
            String apiVersion,
            String kind,
            Metadata metadata,
            ModelSpec model,
            String sysPrompt,
            List<CapabilitySpec> capabilities,
            List<ToolSpec> tools,
            List<IntegrationSpec> integrations,
            List<SubAgentSpec> subAgents,
            SessionPolicy sessionPolicy) {
        this(apiVersion, kind, metadata, model, sysPrompt, capabilities, tools,
                integrations, subAgents, sessionPolicy, null, null);
    }

    /**
     * 规范化：可选段落缺省时补齐安全缺省值，避免 null 出现在本该非空的字段上。
     *
     * @return 字段齐备的智能体声明
     */
    public AgentSpec normalized() {
        return new AgentSpec(
                apiVersion,
                kind,
                metadata,
                model == null ? null : model.normalized(),
                sysPrompt,
                capabilities,
                tools,
                integrations,
                subAgents,
                sessionPolicy.normalized(),
                workspace == null ? null : workspace.normalized(),
                compaction == null ? null : compaction.normalized());
    }
}
