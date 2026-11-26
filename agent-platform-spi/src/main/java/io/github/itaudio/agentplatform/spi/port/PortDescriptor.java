package io.github.itaudio.agentplatform.spi.port;

/**
 * 端口描述 —— 端口本身的<b>静态元数据</b>。
 *
 * <p><b>它不参与解析</b>：端口描述回答的是「这个端口是干什么的、
 * 边界在哪、能否降级」，而<b>注册与选择</b>的单位是
 * {@link PortImplementationDescriptor}。两者分离的理由：
 * 端口职责是契约的一部分（写一次，全局稳定），
 * 而实现清单会随部署环境变化（每个环境注册的可用实现不同）。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param id         端口标识；不可为空白
 * @param purpose    端口职责说明；不可为空白
 * @param boundary   端口边界说明（职责范围内不做什么）
 * @param degradable 该端口是否允许存在降级实现
 */
public record PortDescriptor(
        String id,
        String purpose,
        String boundary,
        boolean degradable) {

    /**
     * 规范化构造：校验必填字段并去除首尾空白。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    public PortDescriptor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (purpose == null || purpose.isBlank()) {
            throw new IllegalArgumentException("端口职责说明不能为空");
        }
        if (boundary == null) {
            throw new IllegalArgumentException("端口边界说明不能为空");
        }
        id = id.trim();
        purpose = purpose.trim();
        boundary = boundary.trim();
    }
}
