package com.company.bj.agent.platform.spec.port;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Map;

/**
 * 端口选择声明 —— 智能体定义侧对某个端口<b>点名</b>使用哪个实现。
 *
 * <p><b>它落在 spec 模块的原因</b>：选择声明是「智能体定义」的一部分，
 * 会被 {@code IntegrationSpec} 一类的定义对象引用；
 * 而 spec 模块不能反向依赖 spi 模块（否则形成循环依赖），
 * 因此凡是需要出现在定义里的类型都放在 spec 一侧。
 *
 * <p><b>它只表达「意图」，不表达「实现」</b>：定义里写的是
 * 「消息总线用哪一个实现」，而不是「消息总线怎么收发」——
 * 实现细节留在 adapter 的实现类里，换实现无需改定义。
 *
 * <p><b>可被 Jackson 往返</b>：本 record 出现在智能体定义的 JSON/YAML 表示里，
 * 因此字段名 {@code portId} / {@code implementationId} / {@code options}
 * 是公开的数据契约。
 *
 * @param portId         端口标识；不可为空白
 * @param implementationId 被点名使用的实现标识；不可为空白
 * @param options        该次选择的差异化选项；缺省时视为空映射
 */
public record PortSelection(
        String portId,
        String implementationId,
        Map<String, Object> options) {

    /**
     * 规范化构造：校验必填字段，并把选项映射冻结为不可变。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    @JsonCreator
    public PortSelection {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("端口实现标识不能为空");
        }
        portId = portId.trim();
        implementationId = implementationId.trim();
        options = options == null ? Map.of() : Map.copyOf(options);
    }
}
