package io.github.itaudio.agentplatform.spi.governance;

import java.util.Optional;

/**
 * 「当前生效版本」指针契约 —— 智能体名称 → 当前生效版本号。
 *
 * <p><b>为什么是契约而不是某个服务的私有字段</b>：
 * 「哪个版本当前生效」是<b>智能体级别的状态</b>，
 * 注册中心（server 模块）与运行时装配入口（runtime 模块）<b>都要读它</b> ——
 * 若各自实现一份，两边对「当前生效版本」的答案就会不一致
 * （例如注册中心已回滚到 1.0.0，运行时装配入口却仍按版本登记顺序取到 1.1.0）。
 * 把指针做成契约，两边读的是<b>同一个</b>事实。
 *
 * <p><b>与版本实体的分工</b>：本指针只说「现在生效的是哪个版本号」，
 * 不描述版本本身；版本的原文与归档状态在 {@link AgentVersion} 里。
 * 因此回滚<b>只改指针</b>，旧版本实体原封不动。
 *
 * <p><b>租户维度</b>：与存储 SPI 同构 —— 指针表按 {@code (tenantId, agentName)} 分键，
 * 实现方按当前上下文注入租户过滤。两个租户持有同名智能体时，
 * 一方的发布或归档<b>不会</b>清掉另一方的生效版本指针。
 * 与存储 SPI 一样，方法签名里<b>没有</b>租户参数。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 */
public interface CurrentVersionPointer {

    /**
     * 设定某智能体的当前生效版本。
     *
     * @param agentName 智能体名称；不可为空白
     * @param version   版本号；不可为空白
     */
    void set(String agentName, String version);

    /**
     * 查询某智能体的当前生效版本号。
     *
     * @param agentName 智能体名称；不可为空白
     * @return 当前生效版本号；无生效版本时为空
     */
    Optional<String> get(String agentName);

    /**
     * 清除某智能体的当前生效版本指针。
     *
     * @param agentName 智能体名称；不可为空白
     */
    void remove(String agentName);
}
