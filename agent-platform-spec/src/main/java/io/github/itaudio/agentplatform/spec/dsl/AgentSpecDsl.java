package io.github.itaudio.agentplatform.spec.dsl;

import io.github.itaudio.agentplatform.spec.AgentSpec;

/**
 * 代码式定义的基类 —— 以继承方式书写智能体定义。
 *
 * <p><b>用途</b>：业务方在代码里写一个类继承本类，
 * 在 {@link #configure(AgentSpecBuilder)} 中声明模型、提示词、能力与工具，
 * {@link #spec()} 产出与 YAML 解析<b>同构</b>的 {@link AgentSpec}。
 *
 * <p><b>为什么保留继承式入口</b>：构造器式 API（{@link AgentSpecBuilder}）
 * 适合函数式组装；而「一个智能体一个类」是业务侧更常见的组织方式。
 * 两者产出同一种定义，因此混合装配时无需区分来源。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public abstract class AgentSpecDsl {

    /**
     * 配置智能体定义。
     *
     * <p>由子类实现，声明模型、提示词、能力、工具等内容。
     *
     * @param builder 定义构造器
     */
    protected abstract void configure(AgentSpecBuilder builder);

    /**
     * 产出智能体定义。
     *
     * @return 智能体定义
     */
    public final AgentSpec spec() {
        AgentSpecBuilder builder = new AgentSpecBuilder();
        configure(builder);
        return builder.build();
    }
}