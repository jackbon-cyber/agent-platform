package com.company.bj.agent.platform.runtime;

/**
 * 智能体调用端口 —— 平台运行期调用智能体的<b>框架无关契约</b>。
 *
 * <p><b>本类为何仍存在</b>：端口的<b>权威声明</b>已下沉到 spi 层
 * （{@link com.company.bj.agent.platform.spi.capability.AgentInvoker}）——
 * 真实实现落在 adapter，而 adapter 不能依赖 runtime（依赖链
 * {@code core → adapter} 与 {@code runtime → core}，反向依赖会成环），
 * 端口必须位于两者共同的下游。
 *
 * <p>本类作为<b>同签名兼容门面</b>保留：既有调用方的 import 不必修改。
 * 它继承 spi 层的端口契约，因此两者是同一套语义，
 * 且持有本类型的引用可直接当作 spi 端口使用。
 */
public interface AgentInvoker extends com.company.bj.agent.platform.spi.capability.AgentInvoker {
}
