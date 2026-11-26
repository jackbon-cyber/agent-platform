package io.github.itaudio.agentplatform.spi.governance;

import java.util.List;
import java.util.Optional;

/**
 * 平台注册中心客户端 —— <b>供 Maven Plugin 等外部调用方使用</b>的对接契约。
 *
 * <p><b>为什么把注册中心对外契约定成 SPI 而不是只给 REST</b>：
 * {@code agent:deploy} goal 需要在构建期把制品登记到平台。
 * 若只提供 REST，插件必须自带 HTTP 客户端与一堆序列化约定；
 * 而 SPI 形态下，插件可以直接依赖平台提供的<b>进程内客户端实现</b>
 * （本地开发、测试、内网构建机场景），
 * 生产场景再换成 REST 客户端实现 —— 插件代码<b>不改</b>。
 *
 * <p><b>零技术栈类型</b>：只用 JDK 类型，
 * 既不用 Spring 的注解，也不用 HTTP 客户端库，
 * 因此任何调用形态（构建插件 / 命令行 / 服务端内部）都能复用。
 */
public interface AgentRegistryClient {

    /**
     * 发布一个新版本。
     *
     * @param request 发布请求
     * @return 发布后的版本实体
     * @throws IllegalArgumentException 请求缺项时抛出
     */
    AgentVersion publish(PublishRequest request);

    /**
     * 回滚到历史版本 —— 当前生效版本变更，旧版本仍可查。
     *
     * @param agentName 智能体名称
     * @param version   目标版本号
     * @param actor     操作主体标识；不可为空白
     * @return 回滚后当前生效的版本
     * @throws IllegalArgumentException 目标版本不存在或操作主体缺失时抛出
     */
    AgentVersion rollback(String agentName, String version, String actor);

    /**
     * 归档一个版本。
     *
     * @param agentName 智能体名称
     * @param version   目标版本号
     * @param actor     操作主体标识；不可为空白
     * @return 归档后的版本实体
     * @throws IllegalArgumentException 目标版本不存在或操作主体缺失时抛出
     */
    AgentVersion archive(String agentName, String version, String actor);

    /**
     * 列出某名称下的全部版本（含已归档）。
     *
     * @param agentName 智能体名称
     * @return 版本列表
     */
    List<AgentVersion> versions(String agentName);

    /**
     * 查询当前生效的版本。
     *
     * @param agentName 智能体名称
     * @return 当前生效版本；无生效版本时为空
     */
    Optional<AgentVersion> currentVersion(String agentName);

    /**
     * 把智能体共享给指定主体。
     *
     * @param agentName 智能体名称
     * @param version   被共享的版本；空串表示共享全部版本
     * @param grantee   被授权主体标识
     * @param actor     操作主体标识
     * @return 建立后的共享关系
     */
    AgentShare share(String agentName, String version, String grantee, String actor);

    /**
     * 发布请求。
     *
     * @param agentName   智能体名称
     * @param version     版本号
     * @param specYaml    智能体定义原文
     * @param owner       所有者主体标识
     * @param actor       发布者主体标识
     */
    record PublishRequest(
            String agentName,
            String version,
            String specYaml,
            String owner,
            String actor) {

        /**
         * 构造并校验发布请求。
         *
         * @throws IllegalArgumentException 缺项时抛出
         */
        public PublishRequest {
            if (agentName == null || agentName.isBlank()) {
                throw new IllegalArgumentException("智能体名称不能为空");
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("版本号不能为空");
            }
            if (specYaml == null || specYaml.isBlank()) {
                throw new IllegalArgumentException("智能体定义原文不能为空");
            }
            if (owner == null || owner.isBlank()) {
                throw new IllegalArgumentException("所有者主体标识不能为空");
            }
            if (actor == null || actor.isBlank()) {
                throw new IllegalArgumentException("发布者主体标识不能为空");
            }
        }
    }
}
