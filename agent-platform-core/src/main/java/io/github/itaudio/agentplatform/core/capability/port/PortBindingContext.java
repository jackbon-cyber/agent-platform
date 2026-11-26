package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.spi.port.PortRegistry;

/**
 * 端口绑定上下文 —— 绑定器在装配期可用的<b>能力与实例来源</b>。
 *
 * <p><b>它把「端口侧的东西」与「能力侧的东西」都聚到一处</b>，
 * 让绑定器不需要自己依赖端口注册表、能力注册表、能力构造细节。
 *
 * <p><b>为什么实例是「按需供给」而不是「解析时留存」</b>：
 * 端口解析只关心「选中了谁、是不是降级」，
 * 端口实例的创建时机属于部署侧（有些实现要连数据库、要起容器）。
 * 绑定阶段才真正需要实例 —— 那时才知道哪个能力要用它。
 * 于是实例的生命周期收敛在绑定阶段，不会白白创建一堆没人用的连接。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的端口契约。
 */
public interface PortBindingContext {

    /**
     * 返回端口注册表 —— 端口实例的唯一来源。
     *
     * @return 端口注册表
     */
    PortRegistry portRegistry();

    /**
     * 供给指定端口实现的实例。
     *
     * <p><b>为什么不让绑定器自己持有注册表</b>：
     * 绑定器是<b>策略</b>，注册表是<b>基础设施</b>。
     * 让绑定器从上下文取注册表，测试时才能注入替身，
     * 而不必为每个绑定器单独设计构造参数。
     *
     * @param implementationId 实现标识
     * @return 实例；该实现未登记供给时返回空
     */
    java.util.Optional<Object> supplyInstance(String implementationId);

    /**
     * 返回能力侧的<b>后端注册表</b>写入入口。
     *
     * <p><b>为什么用「按类型取注册表」而不是「把所有注册表都列出来」</b>：
     * 能力侧有多个注册表（知识后端、长期记忆存储、情景记忆存储、沙箱后端…），
     * 逐个列出会让本接口随能力数量膨胀。
     * 按类型取，新增能力只在本接口加一个方法。
     *
     * @param registryType 注册表类型
     * @param <T>          注册表类型
     * @return 注册表；该类型不受支持时返回空
     */
    <T> java.util.Optional<T> registry(Class<T> registryType);
}
