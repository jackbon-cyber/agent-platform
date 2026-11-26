package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计中心 REST 接口。
 *
 * <p><b>检索维度</b>：操作主体、目标对象、动作类型、时间范围；
 * 结果按时间升序。
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    /** 审计服务。 */
    private final AuditService auditService;

    /**
     * 构造控制器。
     *
     * @param auditService 审计服务
     */
    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * 检索审计事件。
     *
     * @param actor  操作主体；不限时省略
     * @param target 目标对象；不限时省略
     * @param action 动作类型；不限时省略
     * @param from   起始时刻（含）；不限时省略
     * @param to     结束时刻（含）；不限时省略
     * @return 审计事件列表，按时间升序
     */
    @GetMapping
    public List<AuditEvent> search(
            @RequestParam(value = "actor", required = false) String actor,
            @RequestParam(value = "target", required = false) String target,
            @RequestParam(value = "action", required = false) AuditAction action,
            @RequestParam(value = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(value = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return auditService.search(actor, target, action, from, to);
    }
}
