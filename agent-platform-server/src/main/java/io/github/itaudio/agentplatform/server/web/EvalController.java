// d:\myproject\agent-platform\agent-platform-server\src\main\java\io\github\itaudio\agentplatform\server\web\EvalController.java
package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.EvalRunService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评估运行时入口 —— 经 Harness 签名拦截器鉴权后真实执行评估。
 *
 * <p>路径 {@code /api/v1/eval/run} 已加入 {@code HarnessSecurityConfiguration}
 * 的拦截模式，与执行入口同等验签；本控制器只做参数解包与委托。
 */
@RestController
@RequestMapping("/api/v1/eval")
public final class EvalController {

    /** 评估服务。 */
    private final EvalRunService evalRunService;

    /**
     * 构造控制器。
     *
     * @param evalRunService 评估服务
     */
    public EvalController(EvalRunService evalRunService) {
        this.evalRunService = evalRunService;
    }

    /**
     * 运行一次评估。
     *
     * @param request 请求参数：agentName、version、datasetVersion
     * @return 评估报告
     */
    @PostMapping("/run")
    public ResponseEntity<EvalRunService.EvalReport> run(@RequestBody EvalRunRequest request) {
        return ResponseEntity.ok(evalRunService.run(
                request.agentName(), request.version(), request.datasetVersion()));
    }

    /**
     * 评估请求体。
     *
     * @param agentName      智能体名称
     * @param version        智能体版本；可为空
     * @param datasetVersion 数据集版本；可为空表示当前版本
     */
    public record EvalRunRequest(String agentName, String version, String datasetVersion) {
    }
}
