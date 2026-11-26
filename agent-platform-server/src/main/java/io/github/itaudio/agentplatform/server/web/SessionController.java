package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话生命周期 REST 接口。
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    /** 会话管理器。 */
    private final SessionManager sessionManager;

    /**
     * 构造控制器。
     *
     * @param sessionManager 会话管理器
     */
    public SessionController(SessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    /**
     * 创建一个会话。
     *
     * @param request 创建请求
     * @return 创建后的会话
     */
    @PostMapping
    public ResponseEntity<AgentSession> create(@RequestBody CreateRequest request) {
        AgentSession session = sessionManager.create(
                request.agentName(), request.version(), request.userId());
        return ResponseEntity.status(HttpStatus.CREATED).body(session);
    }

    /**
     * 续用一个会话。
     *
     * @param sessionId 会话标识
     * @return 续用后的会话
     */
    @PostMapping("/{sessionId}/resume")
    public AgentSession resume(@PathVariable("sessionId") String sessionId) {
        return sessionManager.resume(sessionId);
    }

    /**
     * 查询会话。
     *
     * @param sessionId 会话标识
     * @return 会话；不存在时返回 404
     */
    @GetMapping("/{sessionId}")
    public ResponseEntity<AgentSession> find(@PathVariable("sessionId") String sessionId) {
        return sessionManager.find(sessionId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 终止一个会话。
     *
     * @param sessionId 会话标识
     * @return 终止后的会话
     */
    @PostMapping("/{sessionId}/terminate")
    public AgentSession terminate(@PathVariable("sessionId") String sessionId) {
        return sessionManager.terminate(sessionId);
    }

    /**
     * 列出某会话的全部事件。
     *
     * @param sessionId 会话标识
     * @return 事件列表（含此前全部事件）
     */
    @GetMapping("/{sessionId}/events")
    public List<SessionEvent> events(@PathVariable("sessionId") String sessionId) {
        return sessionManager.events(sessionId);
    }

    /**
     * 创建会话请求体。
     *
     * @param agentName 智能体名称
     * @param version   智能体版本
     * @param userId    主体标识
     */
    public record CreateRequest(String agentName, String version, String userId) {
    }
}
