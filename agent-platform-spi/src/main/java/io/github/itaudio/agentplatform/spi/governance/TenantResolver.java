package io.github.itaudio.agentplatform.spi.governance;

/**
 * 租户解析器 —— 平台多租户隔离的<b>唯一入口</b>。
 *
 * <p><b>为什么是 SPI 而不是业务代码里的参数</b>：
 * 租户过滤一旦依赖调用方传参，就必然出现"某处忘了传"的情形 ——
 * 而那种情形返回的是<b>跨租户数据</b>，是数据泄露而非功能缺陷。
 * 因此本契约只提供"当前上下文是谁"这一种问法，
 * 调用方<b>没有</b>传入租户的机会，忘记传的可能性从设计上被消除。
 *
 * <p><b>单租户 → 多租户的切换路径</b>：
 * 单租户阶段由 {@code DefaultTenantResolver} 返回配置中的固定租户；
 * 切到多租户时只需换掉本接口的实现（从网关解析令牌），
 * <b>业务代码一行不改</b> —— 因为业务代码从来就没有租户参数。
 *
 * <p><b>零技术栈类型</b>：本接口只用 JDK 类型，
 * 不出现任何 Web 框架、数据库或安全框架的类型，
 * 使其可在任意运行形态（Spring / 嵌入式 / 批处理）下复用。
 */
public interface TenantResolver {

    /**
     * 返回当前上下文的租户标识。
     *
     * <p>本方法是<b>过滤注入的唯一来源</b> ——
     * 存储层在构造查询条件时一律调用本方法，
     * 不接受调用方传入租户标识。
     *
     * @return 当前租户标识；实现方不得返回 {@code null} 或空白
     */
    String currentTenant();

    /**
     * 按令牌解析租户标识。
     *
     * <p>供需要显式解析外部身份令牌的入口使用（如网关透传的令牌）。
     * 默认实现返回空 —— 单租户部署不需要按令牌区分租户。
     *
     * @param token 身份令牌；可为 {@code null}
     * @return 解析出的租户标识；无法解析时为空
     */
    default java.util.Optional<String> resolve(String token) {
        return java.util.Optional.empty();
    }
}
