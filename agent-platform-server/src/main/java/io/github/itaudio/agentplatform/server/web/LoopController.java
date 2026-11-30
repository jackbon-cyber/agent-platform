package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.loop.LoopClosureFacade;
import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 闭环管理接口 —— 闭环状态的外部观测与推进入口。
 *
 * <p><b>为什么需要它</b>：
 * 闭环的核心断言是「状态轨迹完整、证据链无缺环」——
 * 而要断言这件事，就必须<b>能从外部读到轨迹</b>。
 * 若轨迹只存在于进程内的表里，端到端验证脚本就只能靠日志猜，
 * 那等于没有断言。
 *
 * <p><b>为什么暴露「推进」而不只是「查询」</b>：
 * 闭环的每一步推进都由<b>对应角色的 Agent</b> 发起，
 * 而 Agent 要通过工具调用平台能力 ——
 * 平台必须提供这条路径，否则 Agent 只能去直连数据库，
 * 那会让「推进权矩阵」形同虚设。
 *
 * <p><b>为什么推进接口要显式带角色与证据</b>：
 * 因为<b>推进权与证据是准入条件，不是事后补录的材料</b>。
 * 接口若允许缺省证据，就等于开了一条「无证据推进」的后门 ——
 * 那会让整个准入机制退化。
 */
@RestController
@RequestMapping("/api/v1/loop")
@ConditionalOnProperty(prefix = "agent-platform.loop", name = "enabled", havingValue = "true")
public class LoopController {

    /** 闭环门面。 */
    private final LoopClosureFacade facade;

    /**
     * 以闭环门面构造控制器。
     *
     * @param facade 闭环门面；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopController(LoopClosureFacade facade) {
        if (facade == null) {
            throw new IllegalArgumentException("闭环门面不能为空");
        }
        this.facade = facade;
    }

    /**
     * 推进任务项到目标状态。
     *
     * @param taskId 任务项标识
     * @param request 推进请求
     * @return 推进后的任务项视图
     */
    @PostMapping("/tasks/{taskId}/advance")
    public ResponseEntity<TaskView> advance(
            @PathVariable("taskId") String taskId,
            @RequestBody AdvanceRequest request) {
        EvidenceBundle evidence = EvidenceBundle.of(request.resolveRole().id())
                .withAll(request.evidence());
        facade.advance(taskId, request.resolveRole(), request.resolveTarget(), evidence,
                request.versionBinding().toBinding());
        return ResponseEntity.ok(taskView(taskId));
    }

    /**
     * 查询任务项当前状态与完整轨迹。
     *
     * @param taskId 任务项标识
     * @return 任务项视图
     */
    @GetMapping("/tasks/{taskId}")
    public ResponseEntity<TaskView> task(@PathVariable("taskId") String taskId) {
        return ResponseEntity.ok(taskView(taskId));
    }

    /**
     * 查询待处理任务项 —— 消息丢失后的恢复路径。
     *
     * @param state 状态；缺省表示不限
     * @param role  接手角色；缺省表示不限
     * @return 待处理任务项标识列表
     */
    @GetMapping("/tasks")
    public ResponseEntity<List<String>> pendingTasks(
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "role", required = false) String role) {
        LoopState stateFilter = state == null || state.isBlank() ? null : LoopState.fromId(state);
        LoopRole roleFilter = role == null || role.isBlank() ? null : LoopRole.fromId(role);
        return ResponseEntity.ok(facade.pollPending(stateFilter, roleFilter));
    }

    /**
     * 查询闭环的部署接线状态。
     *
     * <p><b>为什么要暴露降级事实</b>：
     * 「闭环现在跑在内存态任务表上」这件事，
     * 如果只能翻启动日志才知道，那它实际上就等于不可知。
     * 降级必须是一个<b>可查询的事实</b>。
     *
     * @return 接线状态
     */
    @GetMapping("/wiring")
    public ResponseEntity<Map<String, Object>> wiring() {
        Map<String, Object> wiring = new LinkedHashMap<>();
        wiring.put("taskTableConnected", facade.taskTable().isPresent());
        wiring.put("taskTableDegraded", facade.taskTableDegraded());
        wiring.put("taskTableImplementation", facade.taskTableImplementationId().orElse(null));
        wiring.put("taskTableDegradationReason", facade.taskTableDegradationReason().orElse(null));
        wiring.put("gitPlatformConnected", facade.gitPlatform().isPresent());
        wiring.put("gitPlatformDegraded", facade.gitPlatformDegraded());
        wiring.put("gitPlatformImplementation", facade.gitPlatformImplementationId().orElse(null));
        wiring.put("gitPlatformDegradationReason", facade.gitPlatformDegradationReason().orElse(null));
        return ResponseEntity.ok(wiring);
    }

    /**
     * 组装任务项视图。
     *
     * @param taskId 任务项标识
     * @return 任务项视图
     */
    private TaskView taskView(String taskId) {
        List<LoopStateRecord> trajectory = facade.trajectory(taskId);
        LoopStateRecord current = facade.currentState(taskId);
        VersionBinding binding = current == null ? null : current.versionBinding();
        return new TaskView(
                taskId,
                current == null ? null : current.state().id(),
                current == null ? null : current.role().id(),
                binding == null
                        ? new VersionBindingView(null, null, null, null)
                        : new VersionBindingView(
                                binding.codeCommit(), binding.targetBuild(),
                                binding.deployedBuild(), binding.verifyEnvironment()),
                trajectory.stream().map(LoopController::recordView).toList());
    }

    /**
     * 把状态记录转成视图。
     *
     * @param record 状态记录
     * @return 记录视图
     */
    private static RecordView recordView(LoopStateRecord record) {
        return new RecordView(
                record.recordId(),
                record.state().id(),
                record.role().id(),
                record.evidence().fields(),
                record.evidence().collectedBy(),
                record.occurredAt().toString());
    }

    /**
     * 版本绑定视图 —— 对外返回结构。
     *
     * @param codeCommit        代码提交标识
     * @param targetBuild       目标构建标识
     * @param deployedBuild     部署构建标识
     * @param verifyEnvironment 复验环境标识
     */
    public record VersionBindingView(
            String codeCommit,
            String targetBuild,
            String deployedBuild,
            String verifyEnvironment) {

        /**
         * 转为 SPI 的版本绑定。
         *
         * @return 版本绑定
         */
        public VersionBinding toBinding() {
            return new VersionBinding(codeCommit, targetBuild, deployedBuild, verifyEnvironment);
        }
    }

    /**
     * 推进请求。
     *
     * <p><b>为什么角色与目标用字符串而不是枚举</b>：
     * 对外契约里的稳定标识是小写（{@code todo} / {@code find}），
     * 而枚举成员名是大写（{@code TODO} / {@code FIND}）。
     * 若直接让绑定器按枚举名解析，接口只接受大写 ——
     * 而 {@link io.github.itaudio.agentplatform.spi.loop.LoopState#id()} 存在的意义
     * 正是「持久化与对外呈现用小写」。
     * 因此这里收字符串，再经 {@code fromId} 解析，
     * 让「对外标识」与「内部枚举」彻底分开。
     *
     * @param role           发起推进的角色标识
     * @param target         目标状态标识
     * @param evidence       证据字段
     * @param versionBinding 版本绑定
     */
    public record AdvanceRequest(
            String role,
            String target,
            Map<String, String> evidence,
            VersionBindingView versionBinding) {

        /**
         * 规范化构造：证据映射与版本绑定缺省补齐。
         *
         * <p><b>为什么版本绑定要补一个空绑定而不是 {@code null}</b>：
         * SPI 的版本绑定不允许为 {@code null} ——
         * 而「尚未提交、尚未部署」是一个<b>合法状态</b>（发现线推进时就是这样），
         * 用空绑定表达它，比让调用方区分「没填」与「填了空」更不容易出错。
         */
        public AdvanceRequest {
            evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
            versionBinding = versionBinding == null ? new VersionBindingView(null, null, null, null)
                    : versionBinding;
        }

        /**
         * 解析发起推进的角色。
         *
         * @return 角色
         * @throws IllegalArgumentException 标识无法识别时抛出
         */
        public LoopRole resolveRole() {
            return LoopRole.fromId(role);
        }

        /**
         * 解析目标状态。
         *
         * @return 目标状态
         * @throws IllegalArgumentException 标识无法识别时抛出
         */
        public LoopState resolveTarget() {
            return LoopState.fromId(target);
        }
    }

    /**
     * 任务项视图。
     *
     * @param taskId         任务项标识
     * @param state          当前状态
     * @param role           当前推进角色
     * @param versionBinding 当前版本绑定
     * @param trajectory     完整状态轨迹
     */
    public record TaskView(
            String taskId,
            String state,
            String role,
            VersionBindingView versionBinding,
            List<RecordView> trajectory) {

        /**
         * 规范化构造：轨迹缺省补齐为空列表。
         */
        public TaskView {
            trajectory = trajectory == null ? List.of() : List.copyOf(trajectory);
        }
    }

    /**
     * 状态记录视图。
     *
     * @param recordId    记录标识
     * @param state       状态
     * @param role        推进角色
     * @param evidence    证据字段
     * @param collectedBy 采集方
     * @param occurredAt  流转时间
     */
    public record RecordView(
            String recordId,
            String state,
            String role,
            Map<String, String> evidence,
            String collectedBy,
            String occurredAt) {
    }
}
