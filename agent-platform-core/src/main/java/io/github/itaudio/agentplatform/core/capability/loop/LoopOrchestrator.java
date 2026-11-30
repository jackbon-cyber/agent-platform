package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.LoopLine;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 闭环编排器 —— 四条 Loop 的协作与流转。
 *
 * <p><b>为什么消息只作通知，任务表才是真源</b>：
 * 消息可能丢（进程重启、内存降级实现退出即丢）。
 * 若状态真源在消息里，丢一条消息就丢一个状态，
 * 闭环会静默地少做一件事，而且没人知道少了哪件。
 * 所以：状态永远从任务表读，消息只是「有新活了」的提示。
 *
 * <p><b>因此必须提供轮询</b>：
 * 有了「消息只是提示」这个前提，就必须有一条不依赖消息的路径
 * 能发现待处理的任务项，否则丢消息等于丢任务。
 * {@link #pollPending(LoopState, LoopRole)} 就是这条路径。
 *
 * <p><b>职责边界</b>：本类<b>不实现</b>四条 Loop 的内部逻辑 ——
 * 那是四条 AgentSpec 的事。本类只负责：
 * ① 决定某个状态该由哪个角色接手；② 发出通知；③ 提供轮询恢复。
 */
public final class LoopOrchestrator {

    /**
     * 主题前缀 —— 闭环流转通知。
     */
    public static final String TOPIC_PREFIX = "loop.";

    /**
     * 日志门面 —— 用 JDK 内置的 {@link System.Logger}。
     *
     * <p><b>为什么不用框架的日志门面</b>：core 层不依赖具体日志实现，
     * JDK 自带的 {@code System.Logger} 走 {@code java.util.logging}，
     * 无需引入额外依赖即与平台其余部分保持一致。
     */
    private static final System.Logger LOGGER =
            System.getLogger(LoopOrchestrator.class.getName());

    /**
     * 状态到接手的角色的映射。
     *
     * <p><b>为什么这张表不能从推进权矩阵派生</b>：
     * ASSET 线（回归资产沉淀）<b>不推进任务项状态</b> ——
     * 它把跑通路径转为资产候选，但「这个任务项是否解决」由 VERIFY 判定，
     * 不由资产沉淀判定。因此 ASSET 不是推进权矩阵里的角色，
     * 它是 {@code resolve} 之后的一条<b>旁路</b>，不是状态流转的一环。
     *
     * <p><b>那么谁来接手 resolve 之后的任务项</b>：
     * ASSET 线以<b>独立身份</b>接手，它不进状态机 ——
     * 这正是 spec 里「ASSET SHALL NOT 参与问题判定」的落地：
     * 一个不参与判定的角色，不该出现在判定矩阵里。
     *
     * <p><b>为什么用 {@link LoopLine} 而不是 {@link LoopRole}</b>：
     * 两者语义不同 ——
     * {@link LoopRole} 是<b>状态推进权</b>的持有者，{@link LoopLine} 是<b>业务职责</b>的承担者。
     * 把两者混在一个枚举里，就不得不给 ASSET 一个假的推进权集合，
     * 或者为它开一个特例分支 —— 两种都会破坏枚举的语义一致性。
     */
    private static final Map<LoopState, LoopLine> HANDOFF_LINES = buildHandoffLines();
    /**
     * 任务表服务。
     */
    private final LoopTaskTableService taskTableService;

    /**
     * 消息总线端口；可为 {@code null}（此时只走轮询路径）。
     */
    private final MessageBusPort messageBus;

    /**
     * 轮询时的等待时长。
     */
    private final Duration pollTimeout;

    /**
     * 构造各状态的接手业务线映射。
     *
     * @return 不可变映射
     */
    private static Map<LoopState, LoopLine> buildHandoffLines() {
        return Map.of(
                LoopState.TODO, LoopLine.FIX,
                LoopState.DONE, LoopLine.VERIFY,
                LoopState.RESOLVE, LoopLine.ASSET,
                LoopState.REOPEN, LoopLine.FIX,
                LoopState.BLOCK, LoopLine.BUSINESS_ADJUDICATION,
                LoopState.REJECT, LoopLine.BUSINESS_ADJUDICATION);
    }

    /**
     * 以任务表服务构造编排器（不带消息通知）。
     *
     * @param taskTableService 任务表服务；不可为 {@code null}
     */
    public LoopOrchestrator(LoopTaskTableService taskTableService) {
        this(taskTableService, null, Duration.ofSeconds(1));
    }

    /**
     * 以任务表服务与消息总线构造编排器。
     *
     * @param taskTableService 任务表服务；不可为 {@code null}
     * @param messageBus        消息总线端口；可为 {@code null}
     * @param pollTimeout       轮询等待时长；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LoopOrchestrator(LoopTaskTableService taskTableService,
                            MessageBusPort messageBus,
                            Duration pollTimeout) {
        if (taskTableService == null) {
            throw new IllegalArgumentException("任务表服务不能为空");
        }
        if (pollTimeout == null) {
            throw new IllegalArgumentException("轮询等待时长不能为空");
        }
        this.taskTableService = taskTableService;
        this.messageBus = messageBus;
        this.pollTimeout = pollTimeout;
    }

    /**
     * 返回某状态该由哪条业务线接手。
     *
     * <p><b>为什么这条不依赖任务表</b>：
     * 业务线映射是<b>纯规则</b>，与部署配置无关 ——
     * 所以它在任何部署形态下都成立，包括任务表尚未接入时。
     * 提供静态入口是为了让「不持有任务表的调用方」也能查询这条规则。
     *
     * @param state 状态；不可为 {@code null}
     * @return 接手的业务线；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static LoopLine handoffLineOf(LoopState state) {
        if (state == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
        return HANDOFF_LINES.get(state);
    }

    /**
     * 返回某状态该由哪条业务线接手。
     *
     * @param state 状态；不可为 {@code null}
     * @return 接手的业务线；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopLine handoffLineFor(LoopState state) {
        return handoffLineOf(state);
    }

    /**
     * 推进任务项并发出通知。
     *
     * <p><b>通知失败不掩盖推进结果</b>：
     * 状态已经落库了，通知发不出去只意味着「要靠轮询发现」，
     * 而不是「推进失败」。因此通知异常被记录而不抛出 ——
     * 状态真源在任务表，通知丢失可由轮询恢复。
     *
     * @param taskId         任务项标识；不可为空白
     * @param role           发起推进的角色；不可为 {@code null}
     * @param target         目标状态；不可为 {@code null}
     * @param evidence       证据包；不可为 {@code null}
     * @param versionBinding 版本绑定；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws IllegalStateException 推进权不足、版本不一致或并发冲突时抛出
     */
    public void advance(String taskId, LoopRole role, LoopState target,
                        io.github.itaudio.agentplatform.spi.loop.EvidenceBundle evidence,
                        io.github.itaudio.agentplatform.spi.loop.VersionBinding versionBinding) {
        taskTableService.advance(taskId, role, target, evidence, versionBinding);
        notifyHandoff(taskId, target);
    }

    /**
     * 发出接手通知。
     *
     * @param taskId 任务项标识
     * @param target 流转到的状态
     */
    private void notifyHandoff(String taskId, LoopState target) {
        if (messageBus == null) {
            return;
        }
        LoopLine handoff = HANDOFF_LINES.get(target);
        if (handoff == null) {
            return;
        }
        String topic = TOPIC_PREFIX + target.id();
        String payload = "{\"taskId\":\"" + taskId + "\",\"state\":\"" + target.id()
                + "\",\"handoffLine\":\"" + handoff.id() + "\"}";
        try {
            messageBus.publish(new MessageEnvelope(topic, handoff.id(), taskId,
                    payload.getBytes(StandardCharsets.UTF_8), "", ""));
        } catch (RuntimeException exception) {
            // 通知失败不影响已落库的状态 —— 轮询路径能发现这个待办。
            // 但必须留痕：静默吞掉会让「通知从未送达」变得不可察觉。
            LOGGER.log(System.Logger.Level.WARNING,
                    "闭环流转通知发送失败，任务项 " + taskId + " 仍处于 "
                            + target.id() + "，将由轮询兜底: " + exception.getMessage());
        }
    }

    /**
     * 轮询待处理的任务项 —— 消息丢失后的恢复路径。
     *
     * @param state 状态；可为 {@code null} 表示不限
     * @param role  接手角色；可为 {@code null} 表示不限
     * @return 待处理的任务项标识列表
     * @throws io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort.LoopTaskTableException
     *         查询失败时抛出
     */
    public List<String> pollPending(LoopState state, LoopRole role) {
        return taskTableService.findPending(state, role);
    }

    /**
     * 订阅闭环流转通知。
     *
     * @param topic 主题标识；不可为空白
     * @param max   返回条数上限；必须为正整数
     * @return 订阅到的消息列表；无消息时返回空列表
     */
    public List<MessageEnvelope> pollNotifications(String topic, int max) {
        if (messageBus == null) {
            return List.of();
        }
        return messageBus.poll(topic, max, pollTimeout);
    }

    /**
     * 读取任务项的完整状态轨迹。
     *
     * @param taskId 任务项标识
     * @return 状态记录列表，按发生时间升序
     */
    public List<LoopStateRecord> trajectory(String taskId) {
        return taskTableService.trajectory(taskId);
    }
}
