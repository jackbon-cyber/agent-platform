package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能体注册中心 REST 接口。
 *
 * <p><b>路径预留租户维度</b>：本期由网关注入默认租户，
 * 路径不带租户段（单租户阶段）；切到多租户时在路径上加 {@code /{tenantId}} 即可，
 * 业务逻辑不受影响。
 */
@RestController
@RequestMapping("/api/v1/agents")
public class AgentController {

    /** 注册中心服务。 */
    private final AgentRegistryService registryService;

    /**
     * 构造控制器。
     *
     * @param registryService 注册中心服务
     */
    public AgentController(AgentRegistryService registryService) {
        this.registryService = registryService;
    }

    /**
     * 发布一个新版本。
     *
     * @param request 发布请求
     * @return 发布后的版本
     */
    @PostMapping
    public ResponseEntity<AgentVersion> publish(@RequestBody PublishRequest request) {
        AgentVersion published = registryService.publish(
                request.agentName(), request.version(), request.specYaml(),
                request.owner(), request.actor());
        return ResponseEntity.status(HttpStatus.CREATED).body(published);
    }

    /**
     * 列出某名称下的全部版本。
     *
     * @param name 智能体名称
     * @return 版本列表
     */
    @GetMapping("/{name}/versions")
    public List<AgentVersion> versions(@PathVariable("name") String name) {
        return registryService.versions(name);
    }

    /**
     * 查询当前生效版本。
     *
     * @param name 智能体名称
     * @return 当前生效版本；无生效版本时返回 404
     */
    @GetMapping("/{name}/current")
    public ResponseEntity<AgentVersion> current(@PathVariable("name") String name) {
        return registryService.currentVersion(name)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 回滚到历史版本。
     *
     * @param name    智能体名称
     * @param request 回滚请求
     * @return 回滚后当前生效的版本
     */
    @PostMapping("/{name}/rollback")
    public AgentVersion rollback(
            @PathVariable("name") String name, @RequestBody RollbackRequest request) {
        return registryService.rollback(name, request.version(), request.actor());
    }

    /**
     * 归档一个版本。
     *
     * @param name    智能体名称
     * @param request 归档请求
     * @return 归档后的版本
     */
    @PostMapping("/{name}/archive")
    public AgentVersion archive(
            @PathVariable("name") String name, @RequestBody ArchiveRequest request) {
        return registryService.archive(name, request.version(), request.actor());
    }

    /**
     * 把智能体共享给指定主体。
     *
     * @param name    智能体名称
     * @param request 共享请求
     * @return 建立后的共享关系
     */
    @PostMapping("/{name}/shares")
    public io.github.itaudio.agentplatform.spi.governance.AgentShare share(
            @PathVariable("name") String name, @RequestBody ShareRequest request) {
        return registryService.share(name, request.version(), request.grantee(), request.actor());
    }

    /**
     * 列出某主体可见的全部智能体。
     *
     * @param subject 主体标识
     * @return 智能体名称列表
     */
    @GetMapping("/visible")
    public List<String> visible(@RequestParam("subject") String subject) {
        return registryService.visibleAgents(subject);
    }

    /**
     * 发布请求体。
     *
     * @param agentName 智能体名称
     * @param version   版本号
     * @param specYaml  智能体定义原文
     * @param owner     所有者主体标识
     * @param actor     发布者主体标识
     */
    public record PublishRequest(
            String agentName, String version, String specYaml, String owner, String actor) {
    }

    /**
     * 回滚请求体。
     *
     * @param version 目标版本号
     * @param actor   操作主体标识
     */
    public record RollbackRequest(String version, String actor) {
    }

    /**
     * 归档请求体。
     *
     * @param version 目标版本号
     * @param actor   操作主体标识
     */
    public record ArchiveRequest(String version, String actor) {
    }

    /**
     * 共享请求体。
     *
     * @param version 被共享的版本；空串表示共享全部版本
     * @param grantee 被授权主体标识
     * @param actor   授权者主体标识
     */
    public record ShareRequest(String version, String grantee, String actor) {
    }
}
