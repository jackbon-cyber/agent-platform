package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;

/**
 * 平台侧构建器的解析工具。
 *
 * <p><b>依赖方向</b>：core 依赖 spi（{@code spi ← core}），
 * 而 spi 不依赖 adapter。平台侧动作通过 spi 的
 * {@link PlatformAgentBuilder} 契约表达，core 只依赖该契约 ——
 * 不再依赖 adapter 的具体构建器类型。
 *
 * <p><b>为什么用显式解析而不是「能力自己持有 adapter 引用」</b>：
 * 能力的 {@code apply} 契约只拿到 spi 层的 {@link AgentBuilder}，
 * 能力实现不应假设自己拿到的就是框架实现 ——
 * 否则换一套 spi 构建器实现时，能力会静默失效。
 * 本工具把这一假设变成<b>显式失败</b>：拿不到平台构建器就抛异常，
 * 而不是在运行期悄无声息地什么都不做。
 *
 * <p><b>纯 SPI 替身也能装配（R-T4-F6）</b>：解析只依赖 spi 的
 * {@link PlatformAgentBuilder} 接口，不依赖任何具体实现 ——
 * 任何实现了该接口的构建器（包括纯内存测试替身）都能装配
 * 记忆、权限、追踪这四类能力。
 */
public final class PlatformBuilders {

    private PlatformBuilders() {
    }

    /**
     * 解析出平台侧构建器。
     *
     * @param builder spi 层构建器
     * @return 平台侧构建器
     * @throws IllegalArgumentException 构建器为 {@code null} 时抛出
     * @throws IllegalStateException 构建器不是平台侧实现时抛出
     */
    public static PlatformAgentBuilder requirePlatformBuilder(AgentBuilder builder) {
        if (builder == null) {
            throw new IllegalArgumentException("构建器不能为空");
        }
        if (builder instanceof PlatformAgentBuilder platformBuilder) {
            return platformBuilder;
        }
        throw new IllegalStateException(
                "当前能力需要平台侧构建器（框架无关的平台侧动作），"
                        + "但收到的是: " + builder.getClass().getName()
                        + "。请确认构建器实现了 PlatformAgentBuilder。");
    }
}
