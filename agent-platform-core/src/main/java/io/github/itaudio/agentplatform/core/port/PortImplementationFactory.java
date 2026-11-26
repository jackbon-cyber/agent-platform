package io.github.itaudio.agentplatform.core.port;

import java.util.Map;

/**
 * 端口实现的<b>实例工厂</b> —— 端口注册表据此产出可用实例。
 *
 * <p><b>为什么是「工厂」而不是「实例」</b>：
 * 实例的构造依赖<b>部署环境</b> —— broker 地址、endpoint、api-key、
 * 文件路径、向量维度。装配期解析出「本次要用哪个实现」时，
 * 这些参数未必已经齐备，也不该由装配器去猜。
 * 工厂把「怎么造」推迟到真正要用的时候。
 *
 * <p><b>为什么参数是 {@code Map<String, String>} 而非强类型</b>：
 * 每个实现要的参数形态不同（路径、地址、密钥、维度），
 * 用强类型就意味着 SPI 层要出现几十个参数载体类型；
 * 用字符串映射则保持了「参数是部署期的字符串事实」这一真相，
 * 各实现在自己的工厂方法里做解析与校验 ——
 * 解析失败时的错误信息由实现自己给出，最贴近病因。
 *
 * <p><b>工厂可以抛异常</b>：那表示「这个实现在当前环境不可用」。
 * 解析层据此逐级降级到下一个候选实现，并把失败原因记进降级事实。
 *
 * <p><b>零技术栈</b>：本契约只用 JDK 类型。
 */
@FunctionalInterface
public interface PortImplementationFactory {

    /**
     * 产出实例。
     *
     * @param parameters 部署参数；可为 {@code null}（表示无参数）
     * @return 实例；不可为 {@code null}
     * @throws RuntimeException 该实现在当前环境不可用时抛出
     */
    Object create(Map<String, String> parameters);
}
